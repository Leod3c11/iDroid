// SPDX-License-Identifier: GPL-3.0-or-later
//
// Minimal UIKit UIScene launcher stub installed on the iOS Home Screen for an Android app.
// Reads IDroidAndroidPackage from its own Info.plist, writes "<package>\n" to the host
// FIFO /dev/idroid-android-launch so Android opens the native app, and exits cleanly so
// returning Home lands back on SpringBoard instead of a blank placeholder screen.
#import <QuartzCore/QuartzCore.h>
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
  for (int attempt = 0; attempt < 3; ++attempt) {
    int fd = open("/dev/idroid-android-launch", O_WRONLY | O_NONBLOCK | O_CLOEXEC);
    if (fd >= 0) {
      ssize_t n = write(fd, line, total);
      close(fd);
      if (n == (ssize_t)total) return YES;
    }
    usleep(40000);
  }
  return NO;
}

static UIImage *loadBundleIcon(void) {
  NSBundle *bundle = NSBundle.mainBundle;
  for (NSString *name in @[@"AppIcon60x60@3x", @"AppIcon60x60@2x", @"AppIcon76x76@2x"]) {
    NSString *path = [bundle pathForResource:name ofType:@"png"];
    if (path) {
      UIImage *img = [UIImage imageWithContentsOfFile:path];
      if (img) return img;
    }
  }
  return nil;
}

@interface AndroidBridgeSceneDelegate : UIResponder <UIWindowSceneDelegate>
@property(nonatomic, strong) UIWindow *window;
@property(nonatomic, strong) UILabel *subtitleLabel;
@property(nonatomic, assign) CFAbsoluteTime lastTriggerAt;
@property(nonatomic, assign) BOOL exitScheduled;
@end

@implementation AndroidBridgeSceneDelegate

- (void)triggerLaunch:(BOOL)force {
  CFAbsoluteTime now = CFAbsoluteTimeGetCurrent();
  if (!force && (now - self.lastTriggerAt) < 0.8) return;
  self.lastTriggerAt = now;

  NSDictionary *info = NSBundle.mainBundle.infoDictionary;
  NSString *pkg = info[@"IDroidAndroidPackage"];
  BOOL sent = requestAndroidLaunch(pkg);
  if (self.subtitleLabel) {
    self.subtitleLabel.text = sent ? @"Opening on Android…" : @"Android host unavailable — tap to retry";
  }
  if (!self.exitScheduled) {
    self.exitScheduled = YES;
    int64_t delayMs = sent ? 450 : 2500;
    dispatch_after(dispatch_time(DISPATCH_TIME_NOW, delayMs * NSEC_PER_MSEC),
                   dispatch_get_main_queue(), ^{
      _exit(0);
    });
  }
}

- (void)onTapRetry {
  [self triggerLaunch:YES];
}

- (void)scene:(UIScene *)scene
    willConnectToSession:(UISceneSession *)session
                 options:(UISceneConnectionOptions *)connectionOptions {
  if (![scene isKindOfClass:UIWindowScene.class]) return;
  UIWindowScene *windowScene = (UIWindowScene *)scene;
  UIWindow *window = [[UIWindow alloc] initWithWindowScene:windowScene];

  UIViewController *vc = [UIViewController new];
  vc.view.backgroundColor = UIColor.systemBackgroundColor;

  UIStackView *stack = [[UIStackView alloc] init];
  stack.axis = UILayoutConstraintAxisVertical;
  stack.alignment = UIStackViewAlignmentCenter;
  stack.spacing = 14.0;
  stack.translatesAutoresizingMaskIntoConstraints = NO;

  UIImage *icon = loadBundleIcon();
  if (icon) {
    UIImageView *iv = [[UIImageView alloc] initWithImage:icon];
    iv.contentMode = UIViewContentModeScaleAspectFill;
    iv.layer.cornerRadius = 19.0;
    iv.layer.cornerCurve = kCACornerCurveContinuous;
    iv.clipsToBounds = YES;
    iv.translatesAutoresizingMaskIntoConstraints = NO;
    [NSLayoutConstraint activateConstraints:@[
      [iv.widthAnchor constraintEqualToConstant:84.0],
      [iv.heightAnchor constraintEqualToConstant:84.0],
    ]];
    [stack addArrangedSubview:iv];
  }

  UILabel *title = [[UILabel alloc] init];
  title.textAlignment = NSTextAlignmentCenter;
  title.textColor = UIColor.labelColor;
  title.font = [UIFont systemFontOfSize:22.0 weight:UIFontWeightSemibold];
  id name = NSBundle.mainBundle.infoDictionary[@"CFBundleDisplayName"];
  title.text = [name isKindOfClass:NSString.class] ? (NSString *)name : @"";
  [stack addArrangedSubview:title];

  UILabel *sub = [[UILabel alloc] init];
  sub.textAlignment = NSTextAlignmentCenter;
  sub.textColor = UIColor.secondaryLabelColor;
  sub.font = [UIFont systemFontOfSize:14.0 weight:UIFontWeightRegular];
  sub.text = @"Opening on Android…";
  self.subtitleLabel = sub;
  [stack addArrangedSubview:sub];

  UIActivityIndicatorView *spinner =
      [[UIActivityIndicatorView alloc] initWithActivityIndicatorStyle:UIActivityIndicatorViewStyleMedium];
  [spinner startAnimating];
  [stack addArrangedSubview:spinner];

  [vc.view addSubview:stack];
  [NSLayoutConstraint activateConstraints:@[
    [stack.centerXAnchor constraintEqualToAnchor:vc.view.centerXAnchor],
    [stack.centerYAnchor constraintEqualToAnchor:vc.view.centerYAnchor],
    [stack.leadingAnchor constraintGreaterThanOrEqualToAnchor:vc.view.leadingAnchor constant:24.0],
    [stack.trailingAnchor constraintLessThanOrEqualToAnchor:vc.view.trailingAnchor constant:-24.0],
  ]];

  UITapGestureRecognizer *tap =
      [[UITapGestureRecognizer alloc] initWithTarget:self action:@selector(onTapRetry)];
  [vc.view addGestureRecognizer:tap];

  window.rootViewController = vc;
  self.window = window;
  [window makeKeyAndVisible];
  [self triggerLaunch:NO];
}

- (void)sceneDidBecomeActive:(UIScene *)scene {
  [self triggerLaunch:NO];
}

@end

@interface AndroidBridgeDelegate : UIResponder <UIApplicationDelegate>
@end

@implementation AndroidBridgeDelegate

- (BOOL)application:(UIApplication *)application
    didFinishLaunchingWithOptions:(NSDictionary *)options {
  return YES;
}

- (UISceneConfiguration *)application:(UIApplication *)application
    configurationForConnectingSceneSession:(UISceneSession *)connectingSceneSession
                                   options:(UISceneConnectionOptions *)options {
  UISceneConfiguration *config =
      [[UISceneConfiguration alloc] initWithName:@"Default Configuration"
                                     sessionRole:connectingSceneSession.role];
  config.delegateClass = AndroidBridgeSceneDelegate.class;
  return config;
}

@end

int main(int argc, char **argv) {
  @autoreleasepool {
    return UIApplicationMain(argc, argv, nil, NSStringFromClass(AndroidBridgeDelegate.class));
  }
}
