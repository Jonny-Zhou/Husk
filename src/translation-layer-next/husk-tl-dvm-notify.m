/* SPDX-License-Identifier: GPL-2.0-or-later */
/*
 * iOS local notifications for Java apps' android.app.NotificationManager (husk.NotifyNative's natives).
 *
 * A guest app's notifications post through UNUserNotificationCenter under the core app's own
 * identity: title/text/subtitle from the Notification's extras, actions as a per-notification
 * category (foreground when the action's PendingIntent starts an activity, as Android would
 * bring the app forward). Re-posting the same id replaces the delivered notification, which is
 * how progress updates land; those post passive so an update does not banner every second.
 * Taps, action presses and dismissals queue as event strings; Java polls them in input
 * phase 10 and sends the PendingIntents. Authorization is asked on first post.
 */
#import <Foundation/Foundation.h>
#import <UserNotifications/UserNotifications.h>
#include <pthread.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#include "husk-tl-dvm-internal.h"
#include "husk-tl-dvm-javaapp.h"

void tl_log_line(const char *fmt, ...);

#define NAT(fn) static bool fn(jobj *self, const jvalue *a, jvalue *ret)
static jvalue I(int32_t v) { jvalue r; r.j = (uint32_t)v; return r; }
static jvalue Z(bool v) { jvalue r; r.j = v; return r; }
static jvalue L(void *p) { jvalue r; r.j = 0; r.l = p; return r; }

/* ---- events for Java */

static pthread_mutex_t g_ev_lock = PTHREAD_MUTEX_INITIALIZER;
static char **g_ev;
static int g_nev, g_cev;
static _Atomic int g_auth = -1;   /* -1 unknown, 0 denied, 1 granted */

static void emit(NSString *ev)
{
    const char *u = ev.UTF8String;
    pthread_mutex_lock(&g_ev_lock);
    if (g_nev == g_cev) { g_cev = g_cev ? g_cev * 2 : 16; g_ev = realloc(g_ev, (size_t)g_cev * sizeof(*g_ev)); }
    g_ev[g_nev++] = strdup(u ? u : "");
    pthread_mutex_unlock(&g_ev_lock);
    tl_javaapp_touch(10, 0, 0, 0);
}

@interface HuskNotifyDelegate : NSObject <UNUserNotificationCenterDelegate>
@end
@implementation HuskNotifyDelegate
- (void)userNotificationCenter:(UNUserNotificationCenter *)center
    didReceiveNotificationResponse:(UNNotificationResponse *)response
             withCompletionHandler:(void (^)(void))completionHandler
{
    NSString *rid = response.notification.request.identifier;
    NSString *action = response.actionIdentifier;
    if ([action isEqualToString:UNNotificationDefaultActionIdentifier]) emit([@"tap\t" stringByAppendingString:rid]);
    else if ([action isEqualToString:UNNotificationDismissActionIdentifier]) emit([@"dismiss\t" stringByAppendingString:rid]);
    else if ([action hasPrefix:@"act"]) emit([NSString stringWithFormat:@"action\t%@\t%@", rid, [action substringFromIndex:3]]);
    completionHandler();
}
- (void)userNotificationCenter:(UNUserNotificationCenter *)center
       willPresentNotification:(UNNotification *)notification
         withCompletionHandler:(void (^)(UNNotificationPresentationOptions))completionHandler
{
    completionHandler(UNNotificationPresentationOptionBanner | UNNotificationPresentationOptionList | UNNotificationPresentationOptionSound);
}
@end

static HuskNotifyDelegate *g_delegate;

static UNUserNotificationCenter *center(void)
{
    UNUserNotificationCenter *c = [UNUserNotificationCenter currentNotificationCenter];
    if (!g_delegate) {
        g_delegate = [HuskNotifyDelegate new];
        c.delegate = g_delegate;
        [c getNotificationSettingsWithCompletionHandler:^(UNNotificationSettings *s) {
            g_auth = (s.authorizationStatus == UNAuthorizationStatusAuthorized ||
                      s.authorizationStatus == UNAuthorizationStatusProvisional ||
                      s.authorizationStatus == UNAuthorizationStatusEphemeral) ? 1
                   : (s.authorizationStatus == UNAuthorizationStatusDenied ? 0 : -1);
        }];
    }
    return c;
}

static void ensure_authorization(void)
{
    if (g_auth != -1) return;
    [center() requestAuthorizationWithOptions:(UNAuthorizationOptionAlert | UNAuthorizationOptionSound | UNAuthorizationOptionBadge)
                            completionHandler:^(BOOL granted, NSError *error) {
        g_auth = granted ? 1 : 0;
        tl_log_line("notify: authorization %s", granted ? "granted" : "denied");
    }];
}

/* ---- natives */

NAT(N_post)
{
    (void)self;
    const char *idc = tl_jni_string(a[0].l);
    if (!idc) return true;
    NSString *rid = [NSString stringWithUTF8String:idc];
    NSString *title = a[1].l ? [NSString stringWithUTF8String:tl_jni_string(a[1].l) ?: ""] : @"";
    NSString *text = a[2].l ? [NSString stringWithUTF8String:tl_jni_string(a[2].l) ?: ""] : @"";
    NSString *sub = a[3].l ? [NSString stringWithUTF8String:tl_jni_string(a[3].l) ?: ""] : @"";
    bool sound = a[4].z, passive = a[5].z;
    jobj *titles = a[6].l;
    jobj *fg = a[7].l;
    ensure_authorization();
    UNMutableNotificationContent *content = [UNMutableNotificationContent new];
    content.title = title;
    content.body = text;
    if (sub.length) content.subtitle = sub;
    if (sound) content.sound = [UNNotificationSound defaultSound];
    if (@available(iOS 15.0, *)) content.interruptionLevel = passive ? UNNotificationInterruptionLevelPassive : UNNotificationInterruptionLevelActive;
    content.userInfo = @{ @"husk": @YES };
    NSMutableArray<UNNotificationAction *> *actions = [NSMutableArray array];
    if (titles) {
        for (uint32_t i = 0; i < titles->oarr.len; i++) {
            const char *t = tl_jni_string(titles->oarr.v[i]);
            bool fore = fg && i < fg->arr.len && ((uint8_t *)fg->arr.data)[i];
            [actions addObject:[UNNotificationAction actionWithIdentifier:[NSString stringWithFormat:@"act%u", i]
                                                                     title:t ? [NSString stringWithUTF8String:t] : @""
                                                                   options:fore ? UNNotificationActionOptionForeground : UNNotificationActionOptionNone]];
        }
    }
    NSString *catId = [@"husk-" stringByAppendingString:rid];
    content.categoryIdentifier = catId;
    UNNotificationCategory *cat = [UNNotificationCategory categoryWithIdentifier:catId
                                                                         actions:actions
                                                               intentIdentifiers:@[]
                                                                         options:UNNotificationCategoryOptionCustomDismissAction];
    UNUserNotificationCenter *c = center();
    [c getNotificationCategoriesWithCompletionHandler:^(NSSet<UNNotificationCategory *> *existing) {
        NSMutableSet *all = [NSMutableSet setWithSet:existing];
        for (UNNotificationCategory *e in existing) if ([e.identifier isEqualToString:catId]) [all removeObject:e];
        [all addObject:cat];
        [c setNotificationCategories:all];
        UNNotificationRequest *req = [UNNotificationRequest requestWithIdentifier:rid content:content trigger:nil];
        [c addNotificationRequest:req withCompletionHandler:^(NSError *error) {
            if (error) tl_log_line("notify: post %s failed: %s", rid.UTF8String, error.localizedDescription.UTF8String);
        }];
    }];
    return true;
}

NAT(N_cancel)
{
    (void)self;
    const char *idc = tl_jni_string(a[0].l);
    if (!idc) return true;
    NSString *rid = [NSString stringWithUTF8String:idc];
    [center() removeDeliveredNotificationsWithIdentifiers:@[ rid ]];
    [center() removePendingNotificationRequestsWithIdentifiers:@[ rid ]];
    return true;
}

NAT(N_cancelAll)
{
    (void)self;
    [center() removeAllDeliveredNotifications];
    [center() removeAllPendingNotificationRequests];
    return true;
}

NAT(N_authorization)
{
    (void)self;
    (void)center();
    *ret = I(g_auth);
    return true;
}

NAT(N_poll)
{
    (void)self;
    pthread_mutex_lock(&g_ev_lock);
    int n = g_nev;
    char **evs = g_ev;
    g_ev = NULL; g_nev = 0; g_cev = 0;
    pthread_mutex_unlock(&g_ev_lock);
    if (!n) { *ret = L(NULL); return true; }
    jobj *arr = tl_jni_new_obj_array(tl_jni_class("java/lang/String"), (uint32_t)n);
    arr->cls = tl_jni_class("[Ljava/lang/String;");
    arr->refs = 1u << 30;
    for (int i = 0; i < n; i++) { arr->oarr.v[i] = tl_jni_new_string(evs[i]); free(evs[i]); }
    free(evs);
    *ret = L(arr);
    return true;
}

static const struct { const char *name, *sig; dvm_native_fn fn; } k_notify[] = {
    { "post", "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;ZZ[Ljava/lang/String;[Z)V", N_post },
    { "cancel", "(Ljava/lang/String;)V", N_cancel },
    { "cancelAll", "()V", N_cancelAll },
    { "authorization", "()I", N_authorization },
    { "poll", "()[Ljava/lang/String;", N_poll },
    { NULL, NULL, NULL },
};

dvm_native_fn tl_notify_native(const char *name, const char *sig);
dvm_native_fn tl_notify_native(const char *name, const char *sig)
{
    for (int i = 0; k_notify[i].name; i++) if (!strcmp(k_notify[i].name, name) && !strcmp(k_notify[i].sig, sig)) return k_notify[i].fn;
    return NULL;
}
