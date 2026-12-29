#import "../JavaRemoteNetwork.h"
#import <Network/Network.h>
#import <Network/NSURLSession+Network.h>
#include <stdatomic.h>

extern void GRGoLogout(void);
extern void GRGoSetNetwork(const char *);
extern char *GRGoNetworkState(int);
extern char *GRGoSource(const char *);
extern char *GRGoPath(const char *);
extern char *GRGoProxy(const char *, int);
extern void GRGoRegister(const char *,int);
extern void GRGoWarm(const char *);
static atomic_bool grEmbedded;
static NSMutableDictionary<NSString *,NSArray *> *grRouteHints;
static BOOL grStorageError;

static NSString *GRString(char *owned) {
    if (!owned) return nil;
    NSString *text = [NSString stringWithUTF8String:owned];
    free(owned);
    return text;
}

int GRUseEmbedded(void) { return atomic_load(&grEmbedded) ? 1 : 0; }

static void GRNetworkAccount(NSString *profile) {
    NSCAssert(NSThread.isMainThread, @"Use the main queue for account changes");
    BOOL use = NO;
    if (@available(iOS 17.0, *))
        use = profile.length > 0;
    if (GRUseEmbedded()) GRGoSetNetwork(NULL);
    atomic_store(&grEmbedded,use);
    grStorageError = NO;
    @synchronized(NSProcessInfo.processInfo) { grRouteHints = [NSMutableDictionary dictionary]; }
    if (!use) return;
    NSFileManager *manager = NSFileManager.defaultManager;
    NSURL *base = [manager URLForDirectory:NSApplicationSupportDirectory inDomain:NSUserDomainMask
                         appropriateForURL:nil create:YES error:nil];
    NSURL *folder = [[base URLByAppendingPathComponent:profile isDirectory:YES] URLByAppendingPathComponent:@"GRTailnet" isDirectory:YES];
    NSDictionary *attrs = @{NSFileProtectionKey:NSFileProtectionCompleteUntilFirstUserAuthentication,
                             NSFilePosixPermissions:@0700};
    if (!folder || ![manager createDirectoryAtURL:folder withIntermediateDirectories:YES attributes:attrs error:nil] ||
        ![folder setResourceValue:@YES forKey:NSURLIsExcludedFromBackupKey error:nil]) {
        grStorageError = YES;
        return;
    }
    GRGoSetNetwork(folder.path.fileSystemRepresentation);
}

NSDictionary *GRNetworkSnapshot(BOOL login) {
    if (!GRUseEmbedded()) return @{@"state":@"system"};
    if (grStorageError) return @{@"state":@"error"};
    NSString *state = GRString(GRGoNetworkState(login));
    NSData *json = [state dataUsingEncoding:NSUTF8StringEncoding];
    id object = json ? [NSJSONSerialization JSONObjectWithData:json options:0 error:nil] : nil;
    return [object isKindOfClass:NSDictionary.class] ? object : @{@"state":@"error"};
}

NSString *GRNetworkTitle(void) {
    NSString *state = GRNetworkSnapshot(NO)[@"state"];
    if ([state isEqual:@"system"]) return @"异地连接";
    if ([state isEqual:@"running"]) return @"内置网络已连接";
    if ([state isEqual:@"login"]) return @"登录 Tailscale";
    if ([state isEqual:@"approval"]) return @"等待网络批准";
    if ([state isEqual:@"error"]) return @"内置网络未连接";
    return @"内置网络连接中";
}

NSString *GREmbeddedSource(NSString *address) {
    return GRUseEmbedded() && address.length ? GRString(GRGoSource(address.UTF8String)) : nil;
}

static NSString *GRPeer(NSString *endpoint) {
    return [endpoint componentsSeparatedByString:@":"].firstObject;
}

void GRRememberNetwork(NSString *address, NSNumber *port, NSString *hint) {
    if (!address.length) return;
    if (GRUseEmbedded()) GRGoRegister(address.UTF8String,port.intValue);
    @synchronized(NSProcessInfo.processInfo) {
        if ([hint isKindOfClass:NSString.class] && [@[@"direct",@"peer",@"derp"] containsObject:hint]) {
            if (grRouteHints.count >= 256) [grRouteHints removeAllObjects];
            grRouteHints[address] = @[hint,@(NSProcessInfo.processInfo.systemUptime)];
        } else [grRouteHints removeObjectForKey:address];
    }
}

NSString *GRNetworkKind(NSString *endpoint) {
    NSString *peer = GRPeer(endpoint);
    if (!peer.length) return @"";
    if (GRUseEmbedded()) {
        NSString *route = GRString(GRGoPath(peer.UTF8String));
        if (route.length) return route;
    }
    @synchronized(NSProcessInfo.processInfo) {
        NSArray *value = grRouteHints[peer];
        if (value.count == 2 && NSProcessInfo.processInfo.systemUptime - [value.lastObject doubleValue] < 22)
            return value.firstObject;
    }
    return @"";
}

NSString *GRNetworkLabel(NSString *endpoint) {
    NSString *kind = GRNetworkKind(endpoint);
    if ([kind isEqual:@"direct"]) return @"P2P 直连";
    if ([kind isEqual:@"peer"]) return @"设备中继";
    if ([kind isEqual:@"derp"]) return @"DERP 中继";
    return GRUseEmbedded() ? @"内置网络 · 探测中" : @"系统网络 · 探测中";
}

void GRWarmNetwork(NSString *endpoint) {
    NSString *peer = GRPeer(endpoint);
    if (GRUseEmbedded() && peer.length) GRGoWarm(peer.UTF8String);
}

BOOL GRConfigureSession(NSURLSessionConfiguration *configuration, NSURL *destination) {
    if (!GRUseEmbedded()) return NO;
    if (@available(iOS 17.0, *)) {
        if (!destination.host.length || !destination.port) return NO;
        // No credentials in URLs, diagnostics or preferences. Never fall back
        // to the physical interface for an unresolved or unknown tailnet peer.
        NSString *value = GRString(GRGoProxy(destination.host.UTF8String,destination.port.intValue));
        NSArray<NSString *> *pair = [value componentsSeparatedByString:@"|"];
        if (pair.count!=2 || pair.firstObject.intValue<1 || pair.lastObject.length!=64) return NO;
        nw_endpoint_t loopback = nw_endpoint_create_host("127.0.0.1",pair.firstObject.UTF8String);
        nw_proxy_config_t proxy = nw_proxy_config_create_socksv5(loopback);
        if (!proxy) return NO;
        nw_proxy_config_set_username_and_password(proxy,"giants",pair.lastObject.UTF8String);
        nw_proxy_config_set_failover_allowed(proxy,false);
        configuration.connectionProxyDictionary = nil;
        configuration.proxyConfigurations = @[proxy];
        return YES;
    }
    return NO;
}
