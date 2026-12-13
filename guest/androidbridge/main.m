// SPDX-License-Identifier: GPL-3.0-or-later
//
// Minimal UIKit launcher stub installed on the iOS Home Screen for an Android app.
// Reads IDroidAndroidPackage from its own Info.plist, writes "<package>\n" to the host
// FIFO /dev/idroid-android-launch so Android opens the native app, and exits cleanly so
// returning Home lands back on SpringBoard instead of a blank placeholder screen.
#import <UIKit/UIKit.h>
#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <string.h>
#include <unistd.h>

static BOOL validPackageName(const char *s, size_t len) {
  if (len < 3 || len > 255) return NO;
  BOOL hasDot = NO;
  for (size_t i = 0; i < len; ++i) {
    unsigned char c = (unsigned char)s[i];
    if (c == '.') {
      if (i == 0 || i + 1 == len || s[i - 1] == '.') return NO;
      hasDot = YES;
    } else if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
                 (c >= '0' && c <= '9') || c == '_')) {
      return NO;
    }
  }
  return hasDot;
}

static BOOL requestAndroidLaunch(NSString *packageName) {
  if (![packageName isKindOfClass:NSString.class] || packageName.length == 0) return NO;
  const char *pkg = packageName.UTF8String;
  if (!pkg) return NO;
  size_t len = strlen(pkg);
  if (!validPackageName(pkg, len)) return NO;

  char line[260];
  memcpy(line, pkg, len);
  line[len] = '\n';
  size_t total = len + 1;

  signal(SIGPIPE, SIG_IGN);
  int fd = open("/dev/idroid-android-launch", O_WRONLY | O_NONBLOCK | O_CLOEXEC);
  if (fd < 0) return NO;
  ssize_t n = write(fd, line, total);
  close(fd);
  return n == (ssize_t)total;
}

@interface AndroidBridgeDelegate : UIResponder <UIApplicationDelegate>
@property(nonatomic, strong) UIWindow *window;
@property(nonatomic, strong) UILabel *statusLabel;
@property(nonatomic, assign) BOOL launching;
@end

@implementation AndroidBridgeDelegate

- (void)triggerLaunch {
  if (self.launching) return;
  self.launching = YES;
  NSDictionary *info = NSBundle.mainBundle.infoDictionary;
  NSString *pkg = info[@"IDroidAndroidPackage"];
  BOOL sent = requestAndroidLaunch(pkg);
  if (!sent && self.statusLabel) {
    self.statusLabel.text = @"Android host unavailable";
  }
  // Exit shortly after handing off to Android so SpringBoard returns to the Home Screen.
  int64_t delayMs = sent ? 300 : 1200;
  dispatch_after(dispatch_time(DISPATCH_TIME_NOW, delayMs * NSEC_PER_MSEC),
                 dispatch_get_main_queue(), ^{
    _exit(0);
  });
}

- (BOOL)application:(UIApplication *)application
    didFinishLaunchingWithOptions:(NSDictionary *)options {
  self.window = [[UIWindow alloc] initWithFrame:UIScreen.mainScreen.bounds];
  UIViewController *vc = [UIViewController new];
  vc.view.backgroundColor = UIColor.blackColor;

  UILabel *label = [[UILabel alloc] initWithFrame:vc.view.bounds];
  label.autoresizingMask = UIViewAutoresizingFlexibleWidth | UIViewAutoresizingFlexibleHeight;
  label.textAlignment = NSTextAlignmentCenter;
  label.textColor = [UIColor colorWithWhite:0.75 alpha:1.0];
  label.font = [UIFont systemFontOfSize:20 weight:UIFontWeightMedium];
  id name = NSBundle.mainBundle.infoDictionary[@"CFBundleDisplayName"];
  label.text = [name isKindOfClass:NSString.class] ? (NSString *)name : @"";
  [vc.view addSubview:label];
  self.statusLabel = label;

  self.window.rootViewController = vc;
  [self.window makeKeyAndVisible];
  [self triggerLaunch];
  return YES;
}

- (void)applicationDidBecomeActive:(UIApplication *)application {
  [self triggerLaunch];
}

@end

int main(int argc, char **argv) {
  @autoreleasepool {
    return UIApplicationMain(argc, argv, nil, NSStringFromClass(AndroidBridgeDelegate.class));
  }
}
