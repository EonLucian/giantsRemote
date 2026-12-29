// iPad Simulator only. Authenticated networking must traverse Apple's NSURLSession,
// the bridge in the app and the real Moonlight socket helpers.
#if TARGET_OS_SIMULATOR
#include "../../moonlight-common/moonlight-common-c/src/JavaRemoteTransport.h"
extern int GRStartSimulation(void);

static BOOL GRFixtureSock(int port) {
    int fd = port ? socket(AF_INET,SOCK_DGRAM,IPPROTO_UDP) : GRLocalRTSP();
    if (fd < 0) return NO;
    struct timeval timeout = {.tv_sec=2};
    setsockopt(fd,SOL_SOCKET,SO_RCVTIMEO,&timeout,sizeof(timeout));
    setsockopt(fd,SOL_SOCKET,SO_SNDTIMEO,&timeout,sizeof(timeout));
    BOOL ok=YES;
    if (port) {
        struct sockaddr_in addr = {0};
        addr.sin_family = AF_INET;
        addr.sin_len = sizeof(addr);
        addr.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
        ok=bind(fd,(struct sockaddr *)&addr,sizeof(addr))==0;
        int local = ok ? GRLocalDatagram(fd,port) : 0;
        addr.sin_port = htons(local);
        ok = local && connect(fd,(struct sockaddr *)&addr,sizeof(addr))==0;
    }
    uint8_t packet[1024], result[1024];
    for (int j=0;j<8 && ok;++j) {
        arc4random_buf(packet,sizeof(packet));
        ok=send(fd,packet,sizeof(packet),0)==sizeof(packet) &&
           recv(fd,result,sizeof(result),port ? 0 : MSG_WAITALL)==sizeof(result) &&
           !memcmp(packet,result,sizeof(packet));
    }
    close(fd);
    return ok;
}

static NSString *GRFixtureExercise(void) {
    NSString *host = @"100.64.9.2";
    if (!GRUseEmbedded() || ![GREmbeddedSource(host) isEqual:@"100.64.9.1"] ||
        ![GRNetworkKind(host) isEqual:@"direct"]) return @"peer";
    NSURLSessionConfiguration *config=NSURLSessionConfiguration.ephemeralSessionConfiguration;
    if (GRConfigureSession(config,[NSURL URLWithString:@"http://100.64.9.3:17881/"]) ||
        GRConfigureSession(config,[NSURL URLWithString:@"http://100.64.9.2:47989/"]) ||
        GRGoBegin(host.UTF8String,48010)) return @"unverified";
    NSURL *url=[NSURL URLWithString:@"http://100.64.9.2:17881/gr-simulator-only"];
    if (!GRConfigureSession(config,url)) return @"proxy";
    config.timeoutIntervalForRequest=4.0;
    config.timeoutIntervalForResource=5.0;
    NSURLSession *session=[NSURLSession sessionWithConfiguration:config];
    dispatch_semaphore_t semaphore=dispatch_semaphore_create(0);
    __block NSString *http=@"timeout";
    NSURLSessionDataTask *task = [session dataTaskWithURL:url completionHandler:^(NSData *data, NSURLResponse *resp, NSError *error) {
        http = error ? [NSString stringWithFormat:@"session %ld",(long)error.code] :
            [data isEqualToData:[@"GR-http" dataUsingEncoding:NSUTF8StringEncoding]] ? @"ok" : @"body";
        dispatch_semaphore_signal(semaphore);
    }];
    [task resume];
    long result=dispatch_semaphore_wait(semaphore,dispatch_time(DISPATCH_TIME_NOW,7*NSEC_PER_SEC));
    [session invalidateAndCancel];
    if (result) return @"timeout";
    if (![http isEqual:@"ok"]) return http;
    NSString *error=nil;
    NSString *expected=GRNetworkSnapshot(NO)[@"owner"];
    NSDictionary *login=JRCTailLogin(host,expected,&error);
    if (!login || !expected.length || ![login[@"source"] isEqual:@"100.64.9.1"] ||
        JRCTailLogin(host,@"foreign",&error) || JRCSource(@"100.64.9.3")) return @"owner-scope";
    JRCAccount *account=[[JRCAccount alloc] initWithLogin:login certificate:[@"fixture" dataUsingEncoding:NSUTF8StringEncoding]];
    if (!account || ![account.name isEqual:expected] || ![account.sourceIP isEqual:login[@"source"]]) return @"identity";
    GRRememberNetwork(host,@47989,@"direct");
    if (!GRConfigureSession(NSURLSessionConfiguration.ephemeralSessionConfiguration,
                            [NSURL URLWithString:@"https://100.64.9.2:47984/"]) ||
        !GRGoBegin(host.UTF8String,48010)) return @"registration";
    if (!GRFixtureSock(0) || !GRFixtureSock(0)) return @"rtsp";
    if (!GRFixtureSock(47998)) return @"video";
    if (!GRFixtureSock(47999)) return @"control";
    if (!GRFixtureSock(48000)) return @"audio";
    GRGoEnd();
    if (GRGoUDP(47998,55444)) return @"shutdown";
    return @"PASS";
}

static void GRRunNetworkFixture(void) {
    static dispatch_once_t once;
    dispatch_once(&once,^{
        dispatch_async(dispatch_get_global_queue(QOS_CLASS_USER_INITIATED,0),^{
            NSString *result=@"start";
            if (GRStartSimulation()) {
                atomic_store(&grEmbedded,true);
                result=GRFixtureExercise();
                GRGoEnd();
                atomic_store(&grEmbedded,false);
                GRGoSetNetwork(NULL);
            }
            NSURL *folder=[NSFileManager.defaultManager URLsForDirectory:NSCachesDirectory inDomains:NSUserDomainMask].firstObject;
            [result writeToURL:[folder URLByAppendingPathComponent:@"gr-network-check.txt"]
                    atomically:YES encoding:NSUTF8StringEncoding error:nil];
        });
    });
}
#endif
