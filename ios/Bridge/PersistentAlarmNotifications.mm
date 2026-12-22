#import "PersistentAlarmNotifications.h"

#import "PersistentAlarmBridging.h"

Class<PersistentAlarmBridging> PersistentAlarmLibrary(void)
{
  Class library = NSClassFromString(@"PersistentAlarmLibrary");
  // Without it no promise would ever be settled, which is much harder to find.
  NSCAssert(library, @"The Swift part of react-native-persistent-alarm is not linked");
  return library;
}

@implementation PersistentAlarmNotifications

+ (void)receiveReactions
{
  [PersistentAlarmLibrary() receiveReactions];
}

@end
