#import "PersistentAlarm.h"

static void rejectAsUnsupported(RCTPromiseRejectBlock reject)
{
  reject(@"E_UNSUPPORTED", @"iOS support is not implemented yet", nil);
}

@implementation PersistentAlarm

- (void)scheduleAlarm:(NSString *)options
              resolve:(RCTPromiseResolveBlock)resolve
               reject:(RCTPromiseRejectBlock)reject
{
  rejectAsUnsupported(reject);
}

- (void)scheduleReminder:(NSString *)options
                 resolve:(RCTPromiseResolveBlock)resolve
                  reject:(RCTPromiseRejectBlock)reject
{
  rejectAsUnsupported(reject);
}

- (void)complete:(NSString *)id
      occurrence:(NSString *)occurrence
         resolve:(RCTPromiseResolveBlock)resolve
          reject:(RCTPromiseRejectBlock)reject
{
  rejectAsUnsupported(reject);
}

- (void)undoComplete:(NSString *)id
          occurrence:(NSString *)occurrence
             resolve:(RCTPromiseResolveBlock)resolve
              reject:(RCTPromiseRejectBlock)reject
{
  rejectAsUnsupported(reject);
}

- (void)snooze:(NSString *)id
       minutes:(double)minutes
       resolve:(RCTPromiseResolveBlock)resolve
        reject:(RCTPromiseRejectBlock)reject
{
  rejectAsUnsupported(reject);
}

- (void)stopRinging:(RCTPromiseResolveBlock)resolve reject:(RCTPromiseRejectBlock)reject
{
  rejectAsUnsupported(reject);
}

- (void)cancel:(NSString *)id
       resolve:(RCTPromiseResolveBlock)resolve
        reject:(RCTPromiseRejectBlock)reject
{
  rejectAsUnsupported(reject);
}

- (void)getScheduled:(RCTPromiseResolveBlock)resolve reject:(RCTPromiseRejectBlock)reject
{
  rejectAsUnsupported(reject);
}

- (void)getEvents:(double)limit
          resolve:(RCTPromiseResolveBlock)resolve
           reject:(RCTPromiseRejectBlock)reject
{
  rejectAsUnsupported(reject);
}

- (void)acknowledgeEvents:(NSString *)eventIds
                  resolve:(RCTPromiseResolveBlock)resolve
                   reject:(RCTPromiseRejectBlock)reject
{
  rejectAsUnsupported(reject);
}

- (void)getReliability:(RCTPromiseResolveBlock)resolve reject:(RCTPromiseRejectBlock)reject
{
  rejectAsUnsupported(reject);
}

- (void)openSettings:(NSString *)target
             resolve:(RCTPromiseResolveBlock)resolve
              reject:(RCTPromiseRejectBlock)reject
{
  rejectAsUnsupported(reject);
}

- (void)runTest:(NSString *)options
        resolve:(RCTPromiseResolveBlock)resolve
         reject:(RCTPromiseRejectBlock)reject
{
  rejectAsUnsupported(reject);
}

- (void)requestNotificationPermission:(RCTPromiseResolveBlock)resolve
                               reject:(RCTPromiseRejectBlock)reject
{
  rejectAsUnsupported(reject);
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
