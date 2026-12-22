#import <Foundation/Foundation.h>

NS_ASSUME_NONNULL_BEGIN

/// Only needed in an app that sets `UNUserNotificationCenter.delegate` itself.
@interface PersistentAlarmNotifications : NSObject

/// Lets the library receive the reactions on its own notifications. Everything else still goes to
/// the delegate that was set before. Call it in `application:didFinishLaunchingWithOptions:`, after
/// the app has set its delegate.
+ (void)receiveReactions NS_SWIFT_UI_ACTOR;

@end

NS_ASSUME_NONNULL_END
