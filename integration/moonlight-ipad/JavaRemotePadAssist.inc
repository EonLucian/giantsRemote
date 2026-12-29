// Included in JRPadLink. Render only our own signed-in workbench or its
// quality editor. Never capture the UIWindow, other apps, or system dialogs.
- (void)offerSharing {
    if (![_workbench canShareWorkbench]) {
        [self message:@"登录 giantsRemote 并结束搜索后，即可共享工作台。"]; return;
    }
    NSString *text = [NSString stringWithFormat:
        @"允许 %@ 查看工作台、切换设备和修改串流设置？电脑会看到你的设备名称和地址。不能打开其他应用、发起远控、传输文件或确认更新。切到后台或 10 分钟后自动结束。",_link[1]];
    UIAlertController *a = [UIAlertController alertControllerWithTitle:@"允许电脑协助此 iPad？"
        message:text preferredStyle:UIAlertControllerStyleAlert];
    [a addAction:[UIAlertAction actionWithTitle:@"允许本次协助" style:UIAlertActionStyleDefault handler:^(UIAlertAction *action) {
        [self startSharing];
    }]];
    [a addAction:[UIAlertAction actionWithTitle:@"USB 设备控制…" style:UIAlertActionStyleDefault handler:^(UIAlertAction *action) {
        [self offerUSB];
    }]];
    [self addUnpair:a];
    [a addAction:[UIAlertAction actionWithTitle:@"取消" style:UIAlertActionStyleCancel handler:nil]];
    [_owner presentViewController:a animated:YES completion:nil];
}
- (void)offerUSB {
    UIAlertController *a = [UIAlertController alertControllerWithTitle:@"允许电脑通过 USB 操作此 iPad？"
        message:@"仅用于你信任的开发设备。连接数据线并在电脑确认后，该电脑可查看设备画面、点按和滑动，包括其他应用。画面仅在 USB 电脑显示。请勿输入密码。最多 5 分钟，拔线、锁屏或在电脑上停止即可结束。"
        preferredStyle:UIAlertControllerStyleAlert];
    [a addAction:[UIAlertAction actionWithTitle:@"允许本次 USB 控制" style:UIAlertActionStyleDefault handler:^(UIAlertAction *action) {
        [self request:@"usb" post:[NSData data] limit:1024 done:^(NSData *body) {
            id reply = body ? [NSJSONSerialization JSONObjectWithData:body options:0 error:nil] : nil;
            BOOL ok = [reply isKindOfClass:NSDictionary.class] && [reply[@"queued"] isEqual:@YES];
            [self message:ok ? @"请在 60 秒内于电脑核对并确认。拔下 USB 线即可终止。" : @"电脑未就绪，请检查连接并重试。"];
        }];
    }]];
    [a addAction:[UIAlertAction actionWithTitle:@"取消" style:UIAlertActionStyleCancel handler:nil]];
    [_owner presentViewController:a animated:YES completion:nil];
}
- (void)startSharing {
    if (_sharing || !_link || ![self active] || ![_workbench canShareWorkbench]) return;
    [self cancelRequest];
    _sharing = NSUUID.UUID.UUIDString;
    _sequence = 0;
    _deadline = NSProcessInfo.processInfo.systemUptime + 600;
    UIButtonConfiguration *config = [UIButtonConfiguration filledButtonConfiguration];
    config.baseBackgroundColor = UIColor.systemRedColor;
    config.title = @"正在协助 · 停止";
    _stop = [UIButton buttonWithType:UIButtonTypeSystem];
    _stop.configuration = config;
    _stop.accessibilityIdentifier = @"stopPadAssistance";
    [_stop addTarget:self action:@selector(stopSharing) forControlEvents:UIControlEventPrimaryActionTriggered];
    [self scheduleFrame];
}
- (void)stopSharing {
    if (!_sharing) return;
    [self cancelRequest];
    [_stop removeFromSuperview];
    _stop = nil;
    _sharing = nil;
}
- (void)scheduleFrame {
    NSString *session = _sharing;
    dispatch_after(dispatch_time(DISPATCH_TIME_NOW,220*NSEC_PER_MSEC),dispatch_get_main_queue(),^{
        if (session && self->_sharing==session) [self sendFrame];
    });
}
- (JRQualityController *)qualitySheet {
    UINavigationController *nav = (UINavigationController *)_owner.presentedViewController;
    if ([nav isKindOfClass:UINavigationController.class] &&
        [nav.topViewController isKindOfClass:JRQualityController.class] && !nav.presentedViewController)
        return (JRQualityController *)nav.topViewController;
    return nil;
}
- (UIView *)sharedView {
    if (![self active] || !_sharing || ![_workbench canShareWorkbench] ||
        NSProcessInfo.processInfo.systemUptime >= _deadline || !_owner.viewIfLoaded.window.isKeyWindow) return nil;
    if (!_owner.presentedViewController) return _workbench;
    JRQualityController *editor = [self qualitySheet];
    return editor.navigationController.viewIfLoaded;
}
- (void)sendFrame {
    UIView *view = [self sharedView];
    if (!view || !view.window) { [self stopSharing]; return; }
    CGSize size = view.bounds.size;
    if (size.width<100 || size.height<100) { [self stopSharing]; return; }
    UIWindow *window = view.window;
    if (_stop.superview!=window) [window addSubview:_stop];
    [window bringSubviewToFront:_stop];
    _stop.frame = CGRectMake((window.bounds.size.width-164)/2,window.safeAreaInsets.top+3,164,42);
    UIGraphicsImageRendererFormat *format = [UIGraphicsImageRendererFormat defaultFormat];
    format.scale = MIN(1.0,1080.0/MAX(size.width,size.height));
    format.opaque = YES;
    UIGraphicsImageRenderer *renderer = [[UIGraphicsImageRenderer alloc] initWithSize:size format:format];
    __block BOOL drawn = NO;
    NSData *frame = [renderer JPEGDataWithCompressionQuality:0.62 actions:^(UIGraphicsImageRendererContext *ctx) {
        drawn = [view drawViewHierarchyInRect:(CGRect){CGPointZero,size} afterScreenUpdates:NO];
    }];
    if (!drawn || !frame.length || frame.length>GR_PAD_FRAME) { [self stopSharing]; return; }
    NSUInteger seq = ++_sequence;
    NSString *path = [NSString stringWithFormat:@"assist/%@/%lu",_sharing,(unsigned long)seq];
    NSTimeInterval sent = NSProcessInfo.processInfo.systemUptime;
    [self request:path post:frame limit:1024 done:^(NSData *body) {
        id reply = body ? [NSJSONSerialization JSONObjectWithData:body options:0 error:nil] : nil;
        if (![reply isKindOfClass:NSDictionary.class] || !JRCInteger(reply[@"seq"],seq,seq) ||
            [reply[@"cmd"] isEqual:@"stop"]) { [self stopSharing]; return; }
        if (view==[self sharedView] && CGSizeEqualToSize(size,view.bounds.size))
            [self applyInput:reply view:view age:NSProcessInfo.processInfo.systemUptime-sent];
        if (self->_sharing) [self scheduleFrame];
    }];
}
- (void)applyInput:(NSDictionary *)reply view:(UIView *)view age:(double)age {
    id cmd=reply[@"cmd"];
    if ([cmd isEqual:@"save"] || [cmd isEqual:@"cancel"]) {
        JRQualityController *editor = [self qualitySheet];
        if (editor && age<1.5) {
            if ([cmd isEqual:@"save"]) [editor saveSettings]; else [editor closeSheet];
        }
        return;
    }
    id x=reply[@"x"], y=reply[@"y"];
    if (![x isKindOfClass:NSNumber.class] || ![y isKindOfClass:NSNumber.class] ||
        !GRPadInput([x doubleValue],[y doubleValue],age)) return;
    CGPoint p=CGPointMake([x doubleValue]*view.bounds.size.width,[y doubleValue]*view.bounds.size.height);
    UIView *hit = [view hitTest:p withEvent:nil];
    if ([cmd isEqual:@"up"] || [cmd isEqual:@"down"]) {
        for (UIView *v=hit; v && v!=view; v=v.superview) {
            if (![v isKindOfClass:UIScrollView.class]) continue;
            UIScrollView *scroll=(UIScrollView *)v;
            CGFloat maxOffset=scroll.contentSize.height-scroll.bounds.size.height;
            if (maxOffset>0) scroll.contentOffset=CGPointMake(0,MAX(0,MIN(maxOffset,
                scroll.contentOffset.y+([cmd isEqual:@"up"]?-150:150))));
            return;
        }
        return;
    }
    if (![cmd isEqual:@"tap"]) return;
    for (UIView *v=hit; v && v!=view; v=v.superview) {
        if (![v isKindOfClass:UIControl.class]) continue;
        UIControl *control=(UIControl *)v;
        NSString *key=control.accessibilityIdentifier;
        if (!key || !control.enabled) continue;
        if ([control isKindOfClass:UIButton.class] &&
            [@[@"workbenchOpenQuality",@"workbenchBack",@"workbenchSelect",@"workbenchSync"] containsObject:key]) {
            [control sendActionsForControlEvents:UIControlEventPrimaryActionTriggered];
            return;
        }
        CGFloat width=MAX(1,control.bounds.size.width);
        CGFloat fraction=MAX(0,MIN(1,[view convertPoint:p toView:control].x/width));
        if (control.effectiveUserInterfaceLayoutDirection==UIUserInterfaceLayoutDirectionRightToLeft) fraction=1-fraction;
        if ([control isKindOfClass:UISegmentedControl.class] &&
            [@[@"workbenchMode",@"workbenchResolution",@"workbenchFrameRate"] containsObject:key]) {
            UISegmentedControl *segments=(UISegmentedControl *)control;
            if (!segments.numberOfSegments) return;
            segments.selectedSegmentIndex=MIN(segments.numberOfSegments-1,(NSUInteger)(fraction*segments.numberOfSegments));
        } else if ([key isEqual:@"workbenchAutoRate"] && [control isKindOfClass:UISwitch.class]) {
            UISwitch *toggle=(UISwitch *)control;
            toggle.on=!toggle.on;
        } else if ([key isEqual:@"workbenchBitrate"] && [control isKindOfClass:UISlider.class]) {
            UISlider *slider=(UISlider *)control;
            slider.value=slider.minimumValue+fraction*(slider.maximumValue-slider.minimumValue);
        } else return;
        [control sendActionsForControlEvents:UIControlEventValueChanged];
        return;
    }
}
