// SPDX-License-Identifier: GPL-3.0-or-later

// libidroid_vulkan.so: the Vulkan loader of a gpu-host given --driver PATH (gpu-host.cpp,
// use_driver), where a bundled or user-supplied Vulkan driver (Mesa Turnip for Adreno, Mesa PanVK
// for Mali, or a custom ICD) replaces the device's vendor driver.
//
// Its soname is libvulkan.so.1, the first name metal2vulkan's runtime opens the loader by, so
// once gpu-host has loaded it (and the library's compile helpers have it preloaded, LD_PRELOAD)
// it is the loader the runtime finds. Its one function, vkGetInstanceProcAddr, loads the driver
// named by IDROID_VULKAN_DRIVER_DIR + IDROID_VULKAN_DRIVER_NAME (default libvulkan_freedreno.so):
//   - Through Android's system libvulkan.so via libadrenotools (zero-copy Android swapchain over
//     VK_ANDROID_native_buffer) using hooks from IDROID_VULKAN_HOOK_DIR.
//   - Or directly as a Vulkan ICD (dlopen + vk_icdNegotiateLoaderICDInterfaceVersion +
//     vk_icdGetInstanceProcAddr) when IDROID_VULKAN_DIRECT=1 is set or libadrenotools fails.
// When IDROID_VULKAN_STRICT=1 is set and neither succeeds, it refuses silent system fallback so
// gpu-host fails cleanly and the app can handle driver selection explicitly.
#include <dlfcn.h>
#include <pthread.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include <adrenotools/driver.h>

typedef void (*VoidFunction)(void);
typedef VoidFunction (*GetInstanceProcAddr)(void* instance, const char* name);
typedef int (*NegotiateIcd)(uint32_t* pSupportedVersion);

static GetInstanceProcAddr target;
static pthread_once_t once = PTHREAD_ONCE_INIT;

static int env_on(const char* key) {
    const char* v = getenv(key);
    return v && v[0] && strcmp(v, "0") != 0;
}

static GetInstanceProcAddr open_adrenotools(const char* dir, const char* hooks, const char* name) {
    if (!dir || !dir[0] || !hooks || !hooks[0] || !name || !name[0]) return NULL;
    void* loader = adrenotools_open_libvulkan(RTLD_NOW, ADRENOTOOLS_DRIVER_CUSTOM, NULL, hooks, dir,
                                              name, NULL, NULL);
    if (!loader) {
        fprintf(stderr, "libidroid_vulkan: adrenotools could not open %s%s\n", dir, name);
        return NULL;
    }
    GetInstanceProcAddr gipa = (GetInstanceProcAddr)dlsym(loader, "vkGetInstanceProcAddr");
    if (gipa) {
        fprintf(stderr, "libidroid_vulkan: loaded via adrenotools: %s%s\n", dir, name);
    } else {
        fprintf(stderr, "libidroid_vulkan: adrenotools loader lacks vkGetInstanceProcAddr\n");
    }
    return gipa;
}

static GetInstanceProcAddr open_direct_icd(const char* dir, const char* name) {
    if (!dir || !dir[0] || !name || !name[0]) return NULL;
    size_t dlen = strlen(dir);
    const char* sep = (dlen > 0 && dir[dlen - 1] == '/') ? "" : "/";
    char full[4096];
    int n = snprintf(full, sizeof full, "%s%s%s", dir, sep, name);
    if (n <= 0 || (size_t)n >= sizeof full) return NULL;
    void* icd = dlopen(full, RTLD_NOW | RTLD_LOCAL);
    if (!icd) {
        fprintf(stderr, "libidroid_vulkan: direct dlopen(%s) failed: %s\n", full, dlerror());
        return NULL;
    }
    NegotiateIcd negotiate = (NegotiateIcd)dlsym(icd, "vk_icdNegotiateLoaderICDInterfaceVersion");
    uint32_t ver = 5;
    if (negotiate) {
        int res = negotiate(&ver);
        if (res != 0) {
            fprintf(stderr, "libidroid_vulkan: direct ICD %s version negotiation returned %d\n",
                    full, res);
        }
    }
    GetInstanceProcAddr gipa = (GetInstanceProcAddr)dlsym(icd, "vk_icdGetInstanceProcAddr");
    if (!gipa) gipa = (GetInstanceProcAddr)dlsym(icd, "vkGetInstanceProcAddr");
    if (!gipa) {
        fprintf(stderr, "libidroid_vulkan: direct ICD %s exports no GetInstanceProcAddr\n", full);
        dlclose(icd);
        return NULL;
    }
    fprintf(stderr, "libidroid_vulkan: loaded as direct ICD: %s (v%u)\n", full, ver);
    return gipa;
}

static void open_loader(void) {
    const char* dir = getenv("IDROID_VULKAN_DRIVER_DIR");
    const char* hooks = getenv("IDROID_VULKAN_HOOK_DIR");
    const char* name = getenv("IDROID_VULKAN_DRIVER_NAME");
    if (!name || !name[0]) name = "libvulkan_freedreno.so";
    const int direct = env_on("IDROID_VULKAN_DIRECT");
    const int strict = env_on("IDROID_VULKAN_STRICT");

    if (dir && dir[0]) {
        if (direct) {
            target = open_direct_icd(dir, name);
            if (!target) target = open_adrenotools(dir, hooks, name);
        } else {
            target = open_adrenotools(dir, hooks, name);
            if (!target) target = open_direct_icd(dir, name);
        }
    }
    if (!target) {
        if (strict && dir && dir[0]) {
            fprintf(stderr, "libidroid_vulkan: failed to load %s%s (strict mode: no fallback)\n",
                    dir, name);
            return;
        }
        fprintf(stderr, "libidroid_vulkan: no driver %s%s: falling back to system libvulkan.so\n",
                dir ? dir : "", name);
        void* loader = dlopen("libvulkan.so", RTLD_NOW | RTLD_LOCAL);
        if (loader) target = (GetInstanceProcAddr)dlsym(loader, "vkGetInstanceProcAddr");
    }
}

__attribute__((visibility("default"))) VoidFunction vkGetInstanceProcAddr(void* instance,
                                                                          const char* name) {
    if (name && strcmp(name, "vkGetInstanceProcAddr") == 0)
        return (VoidFunction)vkGetInstanceProcAddr;
    pthread_once(&once, open_loader);
    return target ? target(instance, name) : NULL;
}
