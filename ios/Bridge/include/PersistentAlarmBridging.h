#import <Foundation/Foundation.h>

NS_ASSUME_NONNULL_BEGIN

typedef void (^PersistentAlarmResolve)(NSString *_Nullable value);
typedef void (^PersistentAlarmReject)(NSString *code, NSString *_Nullable message, NSError *_Nullable error);

/// The functions of the library, for its own use only.
///
/// They are written in Swift. With Swift Package Manager a C++ file cannot see a Swift class, so the
/// Swift side implements this protocol instead. Every function with `resolve` answers exactly once.
@protocol PersistentAlarmBridging <NSObject>

/// Called once while the app launches.
+ (void)start NS_SWIFT_UI_ACTOR;
/// Called when JavaScript is ready. `listener` gets every new event as long as `owner` exists.
+ (void)connect:(id)owner listener:(void (^)(NSString *event))listener;
+ (void)receiveReactions NS_SWIFT_UI_ACTOR;

+ (void)scheduleAlarm:(NSString *)options
              resolve:(PersistentAlarmResolve)resolve
               reject:(PersistentAlarmReject)reject;
+ (void)scheduleReminder:(NSString *)options
                 resolve:(PersistentAlarmResolve)resolve
                  reject:(PersistentAlarmReject)reject;
+ (void)complete:(NSString *)id
      occurrence:(NSString *)occurrence
         resolve:(PersistentAlarmResolve)resolve
          reject:(PersistentAlarmReject)reject;
+ (void)undoComplete:(NSString *)id
          occurrence:(NSString *)occurrence
             resolve:(PersistentAlarmResolve)resolve
              reject:(PersistentAlarmReject)reject;
+ (void)snooze:(NSString *)id
       minutes:(double)minutes
       resolve:(PersistentAlarmResolve)resolve
        reject:(PersistentAlarmReject)reject;
+ (void)stopRinging:(PersistentAlarmResolve)resolve reject:(PersistentAlarmReject)reject;
+ (void)cancel:(NSString *)id
       resolve:(PersistentAlarmResolve)resolve
        reject:(PersistentAlarmReject)reject;
+ (void)getScheduled:(PersistentAlarmResolve)resolve reject:(PersistentAlarmReject)reject;
+ (void)getEvents:(double)limit
          resolve:(PersistentAlarmResolve)resolve
           reject:(PersistentAlarmReject)reject;
+ (void)acknowledgeEvents:(NSString *)eventIds
                  resolve:(PersistentAlarmResolve)resolve
                   reject:(PersistentAlarmReject)reject;
+ (void)getReliability:(PersistentAlarmResolve)resolve reject:(PersistentAlarmReject)reject;
+ (void)openSettings:(NSString *)target
             resolve:(PersistentAlarmResolve)resolve
              reject:(PersistentAlarmReject)reject;
+ (void)runTest:(NSString *)options
        resolve:(PersistentAlarmResolve)resolve
         reject:(PersistentAlarmReject)reject;
+ (void)requestNotificationPermission:(PersistentAlarmResolve)resolve
                               reject:(PersistentAlarmReject)reject;
+ (void)requestAlarmPermission:(PersistentAlarmResolve)resolve
                        reject:(PersistentAlarmReject)reject;

@end

/// The implementation in Swift.
FOUNDATION_EXPORT Class<PersistentAlarmBridging> PersistentAlarmLibrary(void);

NS_ASSUME_NONNULL_END
