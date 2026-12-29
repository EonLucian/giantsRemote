// Explicit QR pairing is independent of the Windows account channel. Device
// credentials, login tokens and file-transfer grants never cross this link.
#import <CoreImage/CoreImage.h>
#include "JavaRemotePadLink.h"

static NSString *GRCurrentBuild(void) {
    id build = [NSBundle.mainBundle objectForInfoDictionaryKey:@"GRBuild"];
    return JRCMatches(build, @"\\A[0-9]{14}\\z") ? build : nil;
}
static NSArray<NSString *> *GRParseLink(NSString *text) {
    if (![text isKindOfClass:NSString.class] || text.length > 160) return nil;
    NSArray<NSString *> *p = [text componentsSeparatedByString:@"|"];
    struct in_addr ip = {0};
    if (p.count != 4 || ![p[0] isEqual:@"GR1"] ||
        !JRCMatches(p[1], @"\\A[0-9.]{7,15}\\z") || inet_pton(AF_INET,p[1].UTF8String,&ip)!=1 ||
        !GRPadAddress(ntohl(ip.s_addr)) || !JRCMatches(p[2], @"\\A[a-f0-9]{64}\\z") ||
        !JRCMatches(p[3], @"\\A[a-f0-9]{64}\\z")) return nil;
    return p;
}
static BOOL GRNewOffer(NSDictionary *info) {
    if (![info isKindOfClass:NSDictionary.class] || !JRCInteger(info[@"size"],1,GR_PAD_MAX_IPA) ||
        !JRCMatches(info[@"build"], @"\\A[0-9]{14}\\z") ||
        !JRCMatches(info[@"sha256"], @"\\A[a-f0-9]{64}\\z")) return NO;
    return GRPadNewer(GRCurrentBuild().UTF8String,[info[@"build"] UTF8String],
                      [info[@"sha256"] UTF8String],[info[@"size"] longLongValue]);
}

typedef void (^GRAnswer)(NSData *body);
@interface GRPadRequest : NSObject <NSURLSessionDataDelegate>
@property(nonatomic,copy) NSString *pin;
@property(nonatomic,strong) NSMutableData *body;
@property(nonatomic,copy) GRAnswer answer;
@property(nonatomic) NSUInteger maximum;
@end
@implementation GRPadRequest
- (void)URLSession:(NSURLSession *)session didReceiveChallenge:(NSURLAuthenticationChallenge *)challenge
 completionHandler:(void (^)(NSURLSessionAuthChallengeDisposition, NSURLCredential *))completion {
    SecTrustRef trust = challenge.protectionSpace.serverTrust;
    if (trust && [challenge.protectionSpace.authenticationMethod isEqual:NSURLAuthenticationMethodServerTrust]) {
        NSArray *chain = CFBridgingRelease(SecTrustCopyCertificateChain(trust));
        NSData *leaf = chain.count ? CFBridgingRelease(SecCertificateCopyData((__bridge SecCertificateRef)chain[0])) : nil;
        if (leaf && [JRCDigest(leaf) isEqual:_pin]) {
            completion(NSURLSessionAuthChallengeUseCredential,[NSURLCredential credentialForTrust:trust]);
            return;
        }
    }
    completion(NSURLSessionAuthChallengeCancelAuthenticationChallenge,nil);
}
- (void)URLSession:(NSURLSession *)session task:(NSURLSessionTask *)task
 willPerformHTTPRedirection:(NSHTTPURLResponse *)response newRequest:(NSURLRequest *)request
 completionHandler:(void (^)(NSURLRequest *))completion { completion(nil); }
- (void)URLSession:(NSURLSession *)session dataTask:(NSURLSessionDataTask *)task didReceiveData:(NSData *)data {
    if (!_body || data.length > _maximum - _body.length) { _body = nil; [task cancel]; return; }
    [_body appendData:data];
}
- (void)URLSession:(NSURLSession *)session task:(NSURLSessionTask *)task didCompleteWithError:(NSError *)error {
    NSHTTPURLResponse *res = (NSHTTPURLResponse *)task.response;
    BOOL ok = !error && [res isKindOfClass:NSHTTPURLResponse.class] && res.statusCode == 200;
    GRAnswer callback = _answer;
    _answer = nil;
    [session finishTasksAndInvalidate];
    if (callback) callback(ok ? _body : nil);
}
@end

@interface JRPadLink : NSObject <UIImagePickerControllerDelegate,UINavigationControllerDelegate,UIDocumentPickerDelegate>
- (instancetype)initWithOwner:(UIViewController *)owner workbench:(JRWorkbenchView *)view;
- (void)open:(BOOL)assist;
- (void)refreshIfNeeded;
- (void)stopSharing;
@end
@implementation JRPadLink {
    __weak UIViewController *_owner;
    __weak JRWorkbenchView *_workbench;
    NSArray<NSString *> *_link;
    NSDictionary *_offer;
    NSDate *_checked;
    NSURLSession *_current;
    NSURL *_package;
    NSFileHandle *_output;
    CC_SHA256_CTX _hash;
    NSUInteger _offset, _generation;
    UIAlertController *_progress;
    NSString *_sharing;
    UIButton *_stop;
    NSTimeInterval _deadline;
    NSUInteger _sequence;
    BOOL _pairForAssist;
    BOOL _waiting;
    BOOL _pairing;
#if TARGET_OS_SIMULATOR
    BOOL _testing;
#endif
}
- (instancetype)initWithOwner:(UIViewController *)owner workbench:(JRWorkbenchView *)view {
    if ((self=[super init])) {
        _owner = owner;
        _workbench = view;
        NSData *stored = JRCRead(@"pad-link-v1");
        if (stored.length) _link = GRParseLink([[NSString alloc] initWithData:stored encoding:NSUTF8StringEncoding]);
        [NSNotificationCenter.defaultCenter addObserver:self selector:@selector(interrupted:)
            name:UIApplicationWillResignActiveNotification object:nil];
    }
    return self;
}
- (BOOL)active {
    return _owner.viewIfLoaded.window && _workbench.window &&
           UIApplication.sharedApplication.applicationState == UIApplicationStateActive;
}
- (void)message:(NSString *)text {
    if (![self active] || _owner.presentedViewController) return;
    UIAlertController *a = [UIAlertController alertControllerWithTitle:@"giantsRemote" message:text
        preferredStyle:UIAlertControllerStyleAlert];
    [a addAction:[UIAlertAction actionWithTitle:@"好" style:UIAlertActionStyleCancel handler:nil]];
    [_owner presentViewController:a animated:YES completion:nil];
}
- (void)cancelRequest {
    _generation++;
    [_current invalidateAndCancel];
    _current = nil;
    [_workbench showUpdate:_offer!=nil busy:NO];
}
- (void)request:(NSString *)path post:(NSData *)data limit:(NSUInteger)limit done:(GRAnswer)done {
    if (!_link || ![self active] || _current) { done(nil); return; }
    NSString *endpoint = [NSString stringWithFormat:@"https://%@:17885/v1/%@",_link[1],path];
    NSMutableURLRequest *r = [NSMutableURLRequest requestWithURL:[NSURL URLWithString:endpoint]];
    r.HTTPMethod = data ? @"POST" : @"GET";
    r.HTTPBody = data;
    [r setValue:[@"Bearer " stringByAppendingString:_link[3]] forHTTPHeaderField:@"Authorization"];
    [r setValue:GRCurrentBuild() forHTTPHeaderField:@"X-GR-Build"];
    [r setValue:NSBundle.mainBundle.bundleIdentifier forHTTPHeaderField:@"X-GR-Bundle"];
    if (data) [r setValue:@"application/octet-stream" forHTTPHeaderField:@"Content-Type"];
    GRPadRequest *receiver = [GRPadRequest new];
    receiver.pin = _link[2];
    receiver.body = [NSMutableData data];
    receiver.maximum = limit;
    NSURLSessionConfiguration *config = JRCAccountOptions();
    if (JRCTailscale(_link[1]) && !GRConfigureSession(config,r.URL)) { done(nil); return; }
    config.timeoutIntervalForRequest = _sharing ? 3 : 10;
    config.timeoutIntervalForResource = _sharing ? 4 : 16;
    config.URLCache = nil;
    config.requestCachePolicy = NSURLRequestReloadIgnoringLocalCacheData;
    _current = [NSURLSession sessionWithConfiguration:config delegate:receiver delegateQueue:NSOperationQueue.mainQueue];
    NSUInteger generation = ++_generation;
    receiver.answer = ^(NSData *body) {
        if (self->_generation != generation) return;
        self->_current = nil;
        done(body);
    };
    [[_current dataTaskWithRequest:r] resume];
}
- (void)refreshIfNeeded {
    if (!_link || _current || _waiting || _sharing || _progress || ![self active] ||
        _owner.presentedViewController || (_checked && -_checked.timeIntervalSinceNow < 90)) return;
    [self check:NO];
}
- (void)open:(BOOL)assist {
    if (![self active] || _owner.presentedViewController || _progress) return;
    if (_sharing) { [self stopSharing]; return; }
    [self cancelRequest];
    if (!_link) { [self pair:assist]; return; }
    if (assist) [self offerSharing]; else [self check:YES];
}
- (void)pair:(BOOL)assist {
    _pairForAssist = assist;
    UIAlertController *a = [UIAlertController alertControllerWithTitle:@"连接你的电脑"
        message:@"在电脑打开 giantsRemote iPad 助手，选择局域网或 Tailscale 地址。拍摄助手中的二维码，或粘贴配对码。请勿与他人分享配对码。"
        preferredStyle:UIAlertControllerStyleAlert];
    [a addTextFieldWithConfigurationHandler:^(UITextField *field) {
        field.placeholder = @"配对码";
        field.secureTextEntry = YES;
        field.autocorrectionType = UITextAutocorrectionTypeNo;
        field.autocapitalizationType = UITextAutocapitalizationTypeNone;
    }];
    UITextField *field = a.textFields.firstObject;
    if ([UIImagePickerController isSourceTypeAvailable:UIImagePickerControllerSourceTypeCamera]) {
        [a addAction:[UIAlertAction actionWithTitle:@"拍摄配对二维码" style:UIAlertActionStyleDefault handler:^(UIAlertAction *action) {
            UIImagePickerController *camera = [UIImagePickerController new];
            camera.sourceType = UIImagePickerControllerSourceTypeCamera;
            camera.delegate = self;
            camera.modalPresentationStyle = UIModalPresentationFullScreen;
            [self->_owner presentViewController:camera animated:YES completion:nil];
        }]];
    }
    [a addAction:[UIAlertAction actionWithTitle:@"使用配对码" style:UIAlertActionStyleDefault handler:^(UIAlertAction *action) {
        [self useCode:field.text];
    }]];
    [a addAction:[UIAlertAction actionWithTitle:@"取消" style:UIAlertActionStyleCancel handler:nil]];
    [_owner presentViewController:a animated:YES completion:nil];
}
- (void)imagePickerControllerDidCancel:(UIImagePickerController *)picker {
    [picker dismissViewControllerAnimated:YES completion:nil];
}
- (void)imagePickerController:(UIImagePickerController *)picker didFinishPickingMediaWithInfo:(NSDictionary *)info {
    UIImage *photo = info[UIImagePickerControllerOriginalImage];
    [picker dismissViewControllerAnimated:YES completion:^{
        dispatch_async(dispatch_get_global_queue(QOS_CLASS_USER_INITIATED,0), ^{
            CIDetector *scanner = [CIDetector detectorOfType:CIDetectorTypeQRCode context:nil
                options:@{CIDetectorAccuracy:CIDetectorAccuracyHigh}];
            NSArray *codes = photo.CGImage ? [scanner featuresInImage:[CIImage imageWithCGImage:photo.CGImage]] : nil;
            NSString *text = codes.count==1 ? [(CIQRCodeFeature *)codes.firstObject messageString] : nil;
            dispatch_async(dispatch_get_main_queue(), ^{ [self useCode:text]; });
        });
    }];
}
- (void)useCode:(NSString *)text {
    NSString *trimmed = [text stringByTrimmingCharactersInSet:NSCharacterSet.whitespaceAndNewlineCharacterSet];
    NSArray *link = GRParseLink(trimmed);
    if (!link) { [self message:@"未识别到有效的配对码，请重试。"]; return; }
    if (![self active] || _link || _owner.presentedViewController) return;
    _link = link;
    _pairing = YES;
    BOOL assist = _pairForAssist;
    [self request:@"info" post:nil limit:4096 done:^(NSData *body) {
        id info = body ? [NSJSONSerialization JSONObjectWithData:body options:0 error:nil] : nil;
        self->_pairing = NO;
        if (![info isKindOfClass:NSDictionary.class] || ![info[@"protocol"] isEqual:@1] ||
            !JRCWrite(@"pad-link-v1",[trimmed dataUsingEncoding:NSUTF8StringEncoding])) {
            self->_link = nil;
            [self message:@"连接失败。请检查网络、配对码及电脑助手状态。"];
            return;
        }
        [self open:assist];
    }];
}
- (void)addUnpair:(UIAlertController *)alert {
    [alert addAction:[UIAlertAction actionWithTitle:@"解除配对" style:UIAlertActionStyleDestructive handler:^(UIAlertAction *a) {
        if (!JRCWrite(@"pad-link-v1",nil)) { [self message:@"钥匙串不可用，未能解除配对。"]; return; }
        [self cancelRequest];
        self->_link=nil; self->_offer=nil; self->_checked=nil;
        [self->_workbench showUpdate:NO busy:NO];
    }]];
}

- (void)check:(BOOL)show {
    _checked = NSDate.date;
    [_workbench showUpdate:_offer!=nil busy:show];
    [self request:@"info" post:nil limit:4096 done:^(NSData *body) {
        id result = body ? [NSJSONSerialization JSONObjectWithData:body options:0 error:nil] : nil;
        NSDictionary *info = [result isKindOfClass:NSDictionary.class] && [result[@"protocol"] isEqual:@1] ? result : nil;
        self->_offer = GRNewOffer(info) ? info : nil;
        [self->_workbench showUpdate:self->_offer!=nil busy:NO];
        if (!show || ![self active] || self->_owner.presentedViewController) return;
        [self showOffer:info];
    }];
}
- (void)showOffer:(NSDictionary *)info {
    NSDictionary *offer = _offer;
    BOOL install = [offer[@"install"] isEqual:@YES];
    NSString *summary = !info ? @"无法连接助手，请检查网络或重新配对。" :
        !info[@"build"] ? @"电脑尚未选择新版安装包。" :
        !offer ? @"电脑目前未提供更高版本。" :
        ![offer[@"download"] isEqual:@YES] && !install ? @"已签名包无法用于这台 iPad，请确认两版的应用标识相同，且电脑未在安装其他版本。" :
        [NSString stringWithFormat:@"新版 %@ · %.1f MB\n%@",offer[@"build"],[offer[@"size"] doubleValue]/1048576.0,
         install ? @"已配对电脑将验证并安装已签名的 IPA，再请求打开新版。请保持 iPad 解锁并通过 USB 连接。"
                 : @"可以下载并导出 IPA。自动安装需电脑上的已签名版本及受信任的 USB 连接。"];
    NSString *msg = [NSString stringWithFormat:@"当前版本 %@\n%@\n\n%@",GRCurrentBuild(),_link[1],summary];
    UIAlertController *a = [UIAlertController alertControllerWithTitle:offer ? @"有新版本" : @"软件更新"
        message:msg preferredStyle:UIAlertControllerStyleAlert];
    if (install) {
        [a addAction:[UIAlertAction actionWithTitle:@"更新并重新打开" style:UIAlertActionStyleDefault handler:^(UIAlertAction *action) {
            [self install:offer];
        }]];
    }
    if (offer && [offer[@"download"] isEqual:@YES]) {
        [a addAction:[UIAlertAction actionWithTitle:@"下载并导出 IPA" style:UIAlertActionStyleDefault handler:^(UIAlertAction *action) {
            [self download:offer];
        }]];
    }
    [self addUnpair:a];
    [a addAction:[UIAlertAction actionWithTitle:@"关闭" style:UIAlertActionStyleCancel handler:nil]];
    [_owner presentViewController:a animated:YES completion:nil];
}
- (void)install:(NSDictionary *)offer {
    if (![self active] || _offer!=offer || !GRNewOffer(offer) || ![offer[@"install"] isEqual:@YES]) return;
    _waiting=YES;
    NSString *path = [@"install/" stringByAppendingString:offer[@"sha256"]];
    [self request:path post:[NSData data] limit:1024 done:^(NSData *body) {
        self->_waiting=NO;
        id result = body ? [NSJSONSerialization JSONObjectWithData:body options:0 error:nil] : nil;
        BOOL queued = [result isKindOfClass:NSDictionary.class] && [result[@"queued"] isEqual:@YES];
        [self message:queued ? @"已请求安装，请在电脑助手中核对设备并确认。安装和重启结果会显示在电脑上。"
                             : @"未能提交更新。请查看电脑助手，核对安装包和 USB 连接后重试。"];
    }];
}
- (void)clearFile {
    [_output closeAndReturnError:nil];
    _output = nil;
    if (_package) [NSFileManager.defaultManager removeItemAtURL:_package error:nil];
    _package = nil;
}
- (void)failedDownload {
    [self clearFile];
    [_progress dismissViewControllerAnimated:YES completion:^{ [self message:@"下载中断或校验失败，请重新检查更新。"]; }];
    _progress = nil;
}
- (void)download:(NSDictionary *)offer {
    if (![self active] || _offer!=offer || !GRNewOffer(offer)) return;
    [self clearFile];
    NSString *filename = [NSString stringWithFormat:@"giantsRemote-%@-%@.ipa",offer[@"build"],NSUUID.UUID.UUIDString];
    _package = [NSURL fileURLWithPath:[NSTemporaryDirectory() stringByAppendingPathComponent:filename]];
    if (![[NSData data] writeToURL:_package options:NSDataWritingWithoutOverwriting|NSDataWritingFileProtectionComplete error:nil] ||
        !(_output = [NSFileHandle fileHandleForWritingToURL:_package error:nil])) {
        [self clearFile]; [self message:@"无法创建临时文件，请检查可用空间。"]; return;
    }
    CC_SHA256_Init(&_hash);
    _offset = 0;
    _progress = [UIAlertController alertControllerWithTitle:@"下载 iPad 更新" message:@"正在连接…"
        preferredStyle:UIAlertControllerStyleAlert];
    __weak typeof(self) weak = self;
    [_progress addAction:[UIAlertAction actionWithTitle:@"取消" style:UIAlertActionStyleCancel handler:^(UIAlertAction *action) {
        typeof(self) owner = weak;
        if (!owner) return;
        [owner cancelRequest]; [owner clearFile]; owner->_progress = nil;
    }]];
    [_owner presentViewController:_progress animated:YES completion:^{ if (self->_progress) [self nextChunk:offer]; }];
}
- (void)nextChunk:(NSDictionary *)offer {
    NSUInteger size = [offer[@"size"] unsignedIntegerValue];
    NSUInteger count = MIN(GR_PAD_CHUNK,size-_offset);
    NSString *path = [NSString stringWithFormat:@"archive/%@/%lu",offer[@"sha256"],(unsigned long)_offset];
    [self request:path post:nil limit:count done:^(NSData *data) {
        if (!self->_progress || ![self active] || self->_offer!=offer || data.length!=count ||
            ![self->_output writeData:data error:nil]) { [self failedDownload]; return; }
        CC_SHA256_Update(&self->_hash,data.bytes,(CC_LONG)data.length);
        self->_offset += count;
        self->_progress.message = [NSString stringWithFormat:@"已下载 %lu%%",(unsigned long)(self->_offset*100/size)];
        if (self->_offset < size) { [self nextChunk:offer]; return; }
        unsigned char digest[CC_SHA256_DIGEST_LENGTH];
        CC_SHA256_Final(digest,&self->_hash);
        if (![JRCHex(digest) isEqual:offer[@"sha256"]] || ![self->_output closeAndReturnError:nil]) {
            [self failedDownload]; return;
        }
        self->_output = nil;
        [self->_progress dismissViewControllerAnimated:YES completion:^{
            if (![self active] || !self->_package) { [self clearFile]; return; }
#if TARGET_OS_SIMULATOR
            if (self->_testing) {
                [self clearFile];
                [self->_workbench showHosts:@[] account:@"演示" status:@"模拟设备"];
                [self startSharing];
                return;
            }
#endif
            UIDocumentPickerViewController *picker = [[UIDocumentPickerViewController alloc]
                initForExportingURLs:@[self->_package] asCopy:YES];
            picker.delegate = self;
            [self->_owner presentViewController:picker animated:YES completion:nil];
        }];
        self->_progress = nil;
    }];
}
- (void)documentPickerWasCancelled:(UIDocumentPickerViewController *)controller { [self clearFile]; }
- (void)documentPicker:(UIDocumentPickerViewController *)controller didPickDocumentsAtURLs:(NSArray<NSURL *> *)urls {
    [self clearFile];
}
- (void)interrupted:(NSNotification *)notification {
    [self stopSharing];
    [self cancelRequest];
    _waiting = NO;
    if (_pairing) { _link = nil; _pairing = NO; }
    if (_progress) {
        [_progress dismissViewControllerAnimated:NO completion:nil];
        _progress = nil;
        [self clearFile];
    }
}
#if TARGET_OS_SIMULATOR
// Uses ephemeral loopback credentials on a simulator with an empty account.
- (void)runLinkFixture {
    NSDictionary *env = NSProcessInfo.processInfo.environment;
    NSString *pin = env[@"GR_PAD_TEST_CERT"], *token = env[@"GR_PAD_TEST_TOKEN"];
    if (_testing || _link || ![self active] || !GRPadField(pin.UTF8String,64,true) ||
        !GRPadField(token.UTF8String,64,true)) return;
    _testing = YES;
    _link = @[@"GR1",@"127.0.0.1",token,pin];
    [self request:@"invalid" post:nil limit:4096 done:^(NSData *wrong) {
        if (wrong) return;
        self->_link = @[@"GR1",@"127.0.0.1",pin,token];
        [self request:@"info" post:nil limit:4096 done:^(NSData *body) {
            id result = body ? [NSJSONSerialization JSONObjectWithData:body options:0 error:nil] : nil;
            if (!GRNewOffer(result)) return;
            self->_offer = result;
            [self download:result];
        }];
    }];
}
#endif
#include "JavaRemotePadAssist.inc"
@end
