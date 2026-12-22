#import "PersistentAlarm.h"

#import <UIKit/UIKit.h>

#import "PersistentAlarmBridging.h"

@implementation PersistentAlarm

/// The user can react to a notification while the app is closed. iOS then starts the app and hands
/// over the reaction as soon as launching has ended, which is long before this module is created.
+ (void)load
{
  [[NSNotificationCenter defaultCenter]
      addObserverForName:UIApplicationDidFinishLaunchingNotification
                  object:nil
                   queue:nil
              usingBlock:^(NSNotification *) {
                [PersistentAlarmLibrary() start];
              }];
}

- (instancetype)init
{
  if (self = [super init]) {
    __weak PersistentAlarm *weakSelf = self;
    [PersistentAlarmLibrary() connect:self
                             listener:^(NSString *event) {
                               [weakSelf emitOnEvent:event];
                             }];
  }
  return self;
}

- (void)scheduleAlarm:(NSString *)options
              resolve:(RCTPromiseResolveBlock)resolve
               reject:(RCTPromiseRejectBlock)reject
{
  [PersistentAlarmLibrary() scheduleAlarm:options resolve:resolve reject:reject];
}

- (void)scheduleReminder:(NSString *)options
                 resolve:(RCTPromiseResolveBlock)resolve
                  reject:(RCTPromiseRejectBlock)reject
{
  [PersistentAlarmLibrary() scheduleReminder:options resolve:resolve reject:reject];
}

- (void)complete:(NSString *)id
      occurrence:(NSString *)occurrence
         resolve:(RCTPromiseResolveBlock)resolve
          reject:(RCTPromiseRejectBlock)reject
{
  [PersistentAlarmLibrary() complete:id occurrence:occurrence resolve:resolve reject:reject];
}

- (void)undoComplete:(NSString *)id
          occurrence:(NSString *)occurrence
             resolve:(RCTPromiseResolveBlock)resolve
              reject:(RCTPromiseRejectBlock)reject
{
  [PersistentAlarmLibrary() undoComplete:id occurrence:occurrence resolve:resolve reject:reject];
}

- (void)snooze:(NSString *)id
       minutes:(double)minutes
       resolve:(RCTPromiseResolveBlock)resolve
        reject:(RCTPromiseRejectBlock)reject
{
  [PersistentAlarmLibrary() snooze:id minutes:minutes resolve:resolve reject:reject];
}

- (void)stopRinging:(RCTPromiseResolveBlock)resolve reject:(RCTPromiseRejectBlock)reject
{
  [PersistentAlarmLibrary() stopRinging:resolve reject:reject];
}

- (void)cancel:(NSString *)id
       resolve:(RCTPromiseResolveBlock)resolve
        reject:(RCTPromiseRejectBlock)reject
{
  [PersistentAlarmLibrary() cancel:id resolve:resolve reject:reject];
}

- (void)getScheduled:(RCTPromiseResolveBlock)resolve reject:(RCTPromiseRejectBlock)reject
{
  [PersistentAlarmLibrary() getScheduled:resolve reject:reject];
}

- (void)getEvents:(double)limit
          resolve:(RCTPromiseResolveBlock)resolve
           reject:(RCTPromiseRejectBlock)reject
{
  [PersistentAlarmLibrary() getEvents:limit resolve:resolve reject:reject];
}

- (void)acknowledgeEvents:(NSString *)eventIds
                  resolve:(RCTPromiseResolveBlock)resolve
                   reject:(RCTPromiseRejectBlock)reject
{
  [PersistentAlarmLibrary() acknowledgeEvents:eventIds resolve:resolve reject:reject];
}

- (void)getReliability:(RCTPromiseResolveBlock)resolve reject:(RCTPromiseRejectBlock)reject
{
  [PersistentAlarmLibrary() getReliability:resolve reject:reject];
}

- (void)openSettings:(NSString *)target
             resolve:(RCTPromiseResolveBlock)resolve
              reject:(RCTPromiseRejectBlock)reject
{
  [PersistentAlarmLibrary() openSettings:target resolve:resolve reject:reject];
}

- (void)runTest:(NSString *)options
        resolve:(RCTPromiseResolveBlock)resolve
         reject:(RCTPromiseRejectBlock)reject
{
  [PersistentAlarmLibrary() runTest:options resolve:resolve reject:reject];
}

- (void)requestNotificationPermission:(RCTPromiseResolveBlock)resolve
                               reject:(RCTPromiseRejectBlock)reject
{
  [PersistentAlarmLibrary() requestNotificationPermission:resolve reject:reject];
}

- (void)requestAlarmPermission:(RCTPromiseResolveBlock)resolve
                        reject:(RCTPromiseRejectBlock)reject
{
  [PersistentAlarmLibrary() requestAlarmPermission:resolve reject:reject];
}

- (std::shared_ptr<facebook::react::TurboModule>)getTurboModule:
    (const facebook::react::ObjCTurboModule::InitParams &)params
{
  return std::make_shared<facebook::react::NativePersistentAlarmSpecJSI>(params);
}

+ (NSString *)moduleName
{
  return @"PersistentAlarm";
}

@end
