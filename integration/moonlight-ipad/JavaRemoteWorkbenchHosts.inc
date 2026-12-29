// MainFrameViewController owns the stream segue. Selection stays local to the
// workbench until the user explicitly starts a connection.
- (void)updateHosts {
    if (!hostScrollView) return;
    if (!_jrcWorkbench) {
        _jrcWorkbench = [[JRWorkbenchView alloc] initWithFrame:hostScrollView.bounds];
        _jrcWorkbench.delegate = self;
        _jrcPadLink = [[JRPadLink alloc] initWithOwner:self workbench:_jrcWorkbench];
        _jrcWorkbench.autoresizingMask = UIViewAutoresizingFlexibleWidth | UIViewAutoresizingFlexibleHeight;
        [hostScrollView addSubview:_jrcWorkbench];
    }
    [_jrcWorkbench showHosts:[[self jrcAccountHosts] sortedArrayUsingSelector:@selector(compareName:)]
                     account:[self jrcAccountName] status:[self jrcAccountStatus]];
    [_jrcWorkbench showInboxStatus:_jrcReceiver.status];
    [self jrcSelectionChanged];
    [_jrcPadLink refreshIfNeeded];
}

- (void)jrcPadLink:(BOOL)assist {
    if (_selectedHost || _background || _jrcSigningOut || self.presentedViewController) return;
    [_jrcPadLink open:assist];
}

- (void)jrcSelectionChanged {
    [_jrcFileSheet checkSelection];
    [_jrcReceiver focus:[_jrcWorkbench currentIdentifier]];
    NSString *key = [_jrcWorkbench currentIdentifier];
    if (key.length && _jrcHosts[key].state == StateOnline && _jrcVerified[key])
        GRWarmNetwork(_jrcRows[key][@"address"]);
}

- (void)jrcOpenInbox {
    if (!_jrcAccount || _jrcSigningOut || _background || _selectedHost || !_jrcReceiver ||
        self.presentedViewController || UIApplication.sharedApplication.applicationState != UIApplicationStateActive) return;
    JRFileInboxSheet *inbox = [[JRFileInboxSheet alloc] initWithReceiver:_jrcReceiver];
    UINavigationController *sheet = [[UINavigationController alloc] initWithRootViewController:inbox];
    sheet.modalPresentationStyle = UIModalPresentationFormSheet;
    sheet.preferredContentSize = CGSizeMake(520, 620);
    [self presentViewController:sheet animated:!UIAccessibilityIsReduceMotionEnabled() completion:nil];
}

- (void)jrcSendFileTo:(TemporaryHost *)host { [self jrcFilePanel:host browsing:NO]; }
- (void)jrcBrowseFilesOn:(TemporaryHost *)host { [self jrcFilePanel:host browsing:YES]; }

- (void)jrcSuperScreen:(TemporaryHost *)host {
    JRCAccount *account = _jrcAccount;
    NSDictionary *peer = [_jrcRows[host.uuid] copy];
    NSData *pin = [_jrcPins[host.uuid] copy];
    if (!account || _background || _jrcSigningOut || _selectedHost || self.presentedViewController ||
        ![_jrcWorkbench isSelected:host] || host.state != StateOnline) return;
    BOOL paired = host.pairState == PairStatePaired && pin.length && [pin isEqual:host.serverCert] &&
        [JRCDigest(pin) isEqual:peer[@"certificate"]] && [host.uuid isEqual:peer[@"id"]] && ![peer[@"removed"] boolValue];
    CGSize viewport = self.view.window.bounds.size;
    JRViewportRaster raster = JRViewportForSuperScreen(viewport.width, viewport.height);
    if (!raster.width) {
        [self jrcAccountMessage:@"当前窗口比例无法自动适配超级屏。请进入全屏后重试。"];
        return;
    }
    UIAlertController *dialog = [UIAlertController alertControllerWithTitle:@"超级屏 · 匹配 iPad 窗口"
        message:paired ? [NSString stringWithFormat:@"请求电脑创建 %d × %d、60 Hz 的扩展屏。请保持当前窗口尺寸，并在 Windows 上确认系统提示。", raster.width, raster.height]
                       : @"请先正常连接一次电脑完成配对，结束串流后再开启超级屏。"
        preferredStyle:UIAlertControllerStyleAlert];
    [dialog addAction:[UIAlertAction actionWithTitle:paired ? @"取消" : @"知道了" style:UIAlertActionStyleCancel handler:nil]];
    if (paired) {
        BOOL (^current)(void) = ^BOOL {
            return self->_jrcAccount == account && !self->_jrcSigningOut && !self->_background && !self->_selectedHost &&
                [self->_jrcWorkbench isSelected:host] && [host.serverCert isEqual:pin] &&
                [self->_jrcPins[host.uuid] isEqual:pin] && [self->_jrcRows[host.uuid][@"address"] isEqual:peer[@"address"]] &&
                UIApplication.sharedApplication.applicationState == UIApplicationStateActive;
        };
        [dialog addAction:[UIAlertAction actionWithTitle:@"请求开启" style:UIAlertActionStyleDefault handler:^(UIAlertAction *action) {
            if (!current()) return;
            CGSize confirmed = self.view.window.bounds.size;
            JRViewportRaster dimensions = JRViewportForSuperScreen(confirmed.width, confirmed.height);
            if (!dimensions.width || dimensions.width != raster.width || dimensions.height != raster.height) {
                // The confirmation described the old size. Do not silently
                // submit a different host mode after rotation or multitasking.
                dispatch_async(dispatch_get_main_queue(), ^{
                    [self jrcAccountMessage:@"窗口尺寸已变化，请按当前尺寸重新请求超级屏。"];
                });
                return;
            }
            NSString *mode = [NSString stringWithFormat:@"fit-%dx%d", dimensions.width, dimensions.height];
            [self->_jrcSyncQueue addOperationWithBlock:^{
                NSString *error = nil, *address = peer[@"address"], *source = JRCSource(address);
                NSDictionary *proof = nil, *reply = nil;
                if (JRVerifyDesktop(account, peer, pin, source, YES, YES, &proof, &error)) {
                    __block BOOL selected;
                    dispatch_sync(dispatch_get_main_queue(), ^{ selected = current(); });
                    if (!selected) return;
                    NSMutableDictionary *request = [proof mutableCopy];
                    request[@"sender"] = account.deviceID;
                    request[@"source"] = source;
                    request[@"target"] = peer[@"id"];
                    request[@"viewportMode"] = mode;
                    NSData *body = [NSJSONSerialization dataWithJSONObject:request options:0 error:NULL];
                    JRFileChannel *channel = [JRFileChannel new];
                    channel.sourceAddress = source;
                    reply = [account signedExchange:address action:@"screen" body:body channel:channel timeout:5 error:&error];
                    [channel close];
                }
                dispatch_async(dispatch_get_main_queue(), ^{
                    if (!current()) return;
                    NSDictionary *messages = @{
                        @"driver":@"请在 Windows 工作台的「账号与设备」中打开超级屏设置，导入驱动后重试。",
                        @"pending":@"请求已发送。请在 Windows 上确认，待电脑显示「超级屏已开启」后再从工作台连接。",
                        @"active":@"电脑报告已有超级屏。连接后请检查画面比例，旧版电脑可能仍使用固定 4:3。",
                        @"different":@"电脑已开启另一种尺寸。请先关闭原超级屏，再按当前窗口重新开启。",
                        @"busy":@"电脑正在处理显示请求，请稍后再试。"
                    };
                    NSString *message = error ?: messages[reply[@"status"] ?: @""] ?: @"暂时无法开启超级屏。";
                    UIViewController *presented = self.presentedViewController;
                    if (presented) {
                        // A local reply may arrive while the confirmation sheet is dismissing.
                        if (presented.isBeingDismissed) {
                            [presented.transitionCoordinator animateAlongsideTransition:nil
                                completion:^(id<UIViewControllerTransitionCoordinatorContext> context) {
                                    if (current() && !self.presentedViewController) [self jrcAccountMessage:message];
                                }];
                        }
                        return;
                    }
                    UIAlertController *result = [UIAlertController alertControllerWithTitle:@"超级屏" message:message
                        preferredStyle:UIAlertControllerStyleAlert];
                    [result addAction:[UIAlertAction actionWithTitle:@"知道了" style:UIAlertActionStyleDefault handler:nil]];
                    [self presentViewController:result animated:YES completion:nil];
                });
            }];
        }]];
    }
    [self presentViewController:dialog animated:YES completion:nil];
}

- (void)jrcFilePanel:(TemporaryHost *)host browsing:(BOOL)browsing {
    JRCAccount *account = _jrcAccount;
    if (!account || _background || _jrcSigningOut || _selectedHost || self.presentedViewController ||
        ![_jrcWorkbench isSelected:host] || host.state != StateOnline || host.pairState != PairStatePaired ||
        UIApplication.sharedApplication.applicationState != UIApplicationStateActive) return;
    NSDictionary *peer = [_jrcRows[host.uuid] copy];
    NSData *pin = [_jrcPins[host.uuid] copy];
    if (!pin.length || ![pin isEqual:host.serverCert] || ![JRCDigest(pin) isEqual:peer[@"certificate"]] ||
        ![peer[@"id"] isEqual:host.uuid] || [peer[@"removed"] boolValue]) return;
    UIViewController<JRFilePanel> *settings;
    if (browsing) {
        JRFileBrowser *browser = [[JRFileBrowser alloc] initWithAccount:account peer:peer pin:pin];
        browser.localPath = _jrcReceiver.folder.localPath;
        settings = browser;
    } else {
        settings = [[JRFileSheet alloc] initWithAccount:account peer:peer pin:pin];
    }
    __weak typeof(self) weakSelf = self;
    settings.isCurrent = ^BOOL {
        typeof(self) owner = weakSelf;
        if (!owner || owner->_jrcAccount != account || owner->_jrcSigningOut || owner->_selectedHost ||
            ![owner->_jrcWorkbench isSelected:host] || owner->_jrcHosts[peer[@"id"]] != host ||
            ![owner->_jrcPins[peer[@"id"]] isEqual:pin] || ![host.serverCert isEqual:pin]) return NO;
        NSDictionary *current = owner->_jrcRows[peer[@"id"]];
        for (NSString *key in @[@"id", @"name", @"certificate", @"address", @"port"])
            if (![current[key] isEqual:peer[key]]) return NO;
        return ![current[@"removed"] boolValue];
    };
    _jrcFileSheet = settings;
    UINavigationController *sheet = [[UINavigationController alloc] initWithRootViewController:settings];
    sheet.modalPresentationStyle = UIModalPresentationFormSheet;
    sheet.modalInPresentation = YES;
    sheet.preferredContentSize = CGSizeMake(560, 664);
    [self presentViewController:sheet animated:!UIAccessibilityIsReduceMotionEnabled() completion:nil];
}

- (void)jrcShowQuality {
    JRQualityController *settings = [JRQualityController new];
    __weak MainFrameViewController *weakSelf = self;
    settings.didSave = ^{ [weakSelf updateHosts]; };
    UINavigationController *sheet = [[UINavigationController alloc] initWithRootViewController:settings];
    sheet.modalPresentationStyle = UIModalPresentationFormSheet;
    sheet.preferredContentSize = CGSizeMake(510, UIContentSizeCategoryIsAccessibilityCategory(self.traitCollection.preferredContentSizeCategory) ? 640 : 464);
    [self presentViewController:sheet animated:!UIAccessibilityIsReduceMotionEnabled() completion:nil];
}

- (void)jrcLaunchDesktop {
    TemporaryHost *host = _selectedHost;
    NSString *account = [self jrcAccountName];
    NSString *endpoint = host.activeAddress;
    NSData *certificate = host.serverCert;
    if (!host || !account.length || !endpoint.length || !certificate.length) {
        [self pairFailed:@"未能确认主机地址和配对证书。请重新连接。"];
        return;
    }

    // Read a fresh list from this paired host, never a cached app or the first
    // entry in the list. The server can change the Desktop ID between launches.
    dispatch_async(dispatch_get_global_queue(QOS_CLASS_USER_INITIATED, 0), ^{
        HttpManager *manager = [[HttpManager alloc] initWithAddress:endpoint httpsPort:host.httpsPort
                                                       serverCert:certificate];
        AppListResponse *response = [AppListResponse new];
        NSURLRequest *request = [manager newAppListRequest];
        if (request) {
            [manager executeRequestSynchronously:[HttpRequest requestForResponse:response withUrlRequest:request]];
        }
        TemporaryApp *desktop = nil;
        if ([response isStatusOk]) {
            for (TemporaryApp *app in [response getAppList]) {
                if (app.id.length && app.name.length && [app.name caseInsensitiveCompare:@"Desktop"] == NSOrderedSame) {
                    desktop = app;
                    break;
                }
            }
        }

        dispatch_async(dispatch_get_main_queue(), ^{
            if (self->_selectedHost != host) return;
            [self hideLoadingFrame:^{
                if (self->_selectedHost != host) return;
                [self showHostSelectionView];
                [self updateHosts];
                if (![account isEqualToString:[self jrcAccountName]] ||
                    ![[self jrcAccountHosts] containsObject:host] ||
                    ![host.activeAddress isEqualToString:endpoint] ||
                    ![host.serverCert isEqualToData:certificate] ||
                    UIApplication.sharedApplication.applicationState != UIApplicationStateActive) return;
                if (!desktop) {
                    NSString *message = [response isStatusOk]
                        ? @"这台电脑未提供 Desktop。请检查 Windows 端的远程桌面配置。"
                        : @"未能读取远程桌面信息。请检查网络和设备配对状态后重试。";
                    UIAlertController *alert = [UIAlertController alertControllerWithTitle:@"无法打开桌面"
                        message:message preferredStyle:UIAlertControllerStyleAlert];
                    [alert addAction:[UIAlertAction actionWithTitle:@"好" style:UIAlertActionStyleDefault handler:nil]];
                    [self presentViewController:alert animated:YES completion:nil];
                    return;
                }
                desktop.host = host;
                [self prepareToStreamApp:desktop];
                [self->_jrcReceiver stream:self->_jrcRows[host.uuid] pin:certificate];
                [self performSegueWithIdentifier:@"createStreamFrame" sender:nil];
            }];
        });
    });
}
