// This mode is deliberately unavailable on legacy hosts that silently discard
// touch on the virtual-desktop path, even if the generic Moonlight bit is set.
- (NSDictionary *)jrcTabletGrant {
    if (_jrcTabletBlocked || !_jrcReady || !_jrcLayoutReady || !_jrcRasterSafe || _jrcWatchOnly || _jrcClosing || _jrcEnded || _jrcInactive ||
        _jrcViewport.hidden || !_jrcViewport.window || _streamView.superview != _jrcViewport ||
        !CGSizeEqualToSize(_jrcLastSize, _scrollView.bounds.size) ||
        self.streamConfig.jrScreenKey.length || _jrcScreens.count != 1 ||
        _jrcLive.queued || _jrcLive.expecting || _jrcLivePosting ||
        !(LiGetHostFeatureFlags() & LI_FF_PEN_TOUCH_EVENTS)) return nil;
    NSDictionary *report = _jrcDesktop.latestReport, *grant = report[@"nativeTouch"];
    NSDictionary *tile = _jrcScreens.firstObject;
    JRLiveReport live;
    uint64_t generation, epoch, serial;
    if (![grant isKindOfClass:NSDictionary.class] || ![grant[@"route"] isEqual:@"owned-vdd-v1"] ||
        !JRDesktopBoolean(grant[@"enabled"]) || ![grant[@"enabled"] boolValue] ||
        ![report[@"displays"] isEqual:_jrcScreens] || CGRectIsNull(JRCanvas(_jrcScreens)) ||
        ![grant[@"display"] isEqual:tile] || ![tile[@"id"] isEqual:_jrcScreenID] ||
        !JRDesktopUInt64(grant[@"generation"], &generation) || !generation ||
        !JRDesktopUInt64(grant[@"epoch"], &epoch) || !epoch ||
        !JRDesktopUInt64(grant[@"serial"], &serial) ||
        !JRReadLiveFormat(report[@"liveFormat"], &live) || live.pending || live.rejected ||
        live.epoch != epoch || live.serial != serial || epoch != _jrcLive.host.epoch ||
        serial != _jrcLive.host.serial || !JRLiveSame(live.actual, _jrcLive.host.actual) ||
        self.streamConfig.width != live.actual.width || self.streamConfig.height != live.actual.height) return nil;
    CGSize clip = _jrcViewport.bounds.size, screen = JRDisplayRect(tile).size;
    CGSize decoded = [_streamView jrcObservedRaster];
    if (!CGSizeEqualToSize(decoded, _jrcLastRaster) ||
        JRViewportCheck(_scrollView.bounds.size.width, _scrollView.bounds.size.height,
            screen.width, screen.height, screen.width, screen.height,
            live.actual.width, live.actual.height, decoded.width, decoded.height) != JRFitAligned ||
        !JRPadSameAspect(clip.width, clip.height, screen.width, screen.height) ||
        !JRPadSameAspect(live.actual.width, live.actual.height, screen.width, screen.height)) return nil;
    if (_jrcTablet.on && (_scrollView.zoomScale != 1 || _scrollView.scrollEnabled ||
        !CGPointEqualToPoint(_scrollView.contentOffset, CGPointZero))) return nil;
    return grant;
}

- (void)jrcRefreshTablet {
    NSDictionary *grant = [self jrcTabletGrant];
    if (_jrcTablet.on && ([_streamView jrcTabletFault] || ![_jrcTabletGrant isEqual:grant])) {
        [_streamView jrcCancelTablet];
        _jrcTabletBlocked = YES;
    }
    _jrcTablet.enabled = _jrcTablet.on || (grant && ![_streamView jrcTabletFault]);
    _jrcTabletHint.text = _jrcTablet.on ?
        (_jrcTabletBlocked ? @"触控已暂停。请关闭平板触控，核对屏幕后再试。" :
                             @"单指滚动、双指缩放由远端应用处理。键盘请用面板打开。") :
        ([_streamView jrcTabletFault] ? @"触控发送中断，请重新连接。当前使用鼠标模式。" :
         (grant ? @"仅本次会话，保留外接鼠标。" : @"当前主机或画面不支持原生触控，使用鼠标模式。"));
}

- (void)jrcToggleTablet {
    // Changes occur only inside the panel, while stream input is suspended.
    [_streamView jrcCancelTablet];
    _jrcTabletBlocked = NO;
    if (_jrcTablet.on) {
        [_scrollView setZoomScale:1 animated:NO];
        _scrollView.contentOffset = CGPointZero;
        _scrollView.scrollEnabled = NO;
        _scrollView.pinchGestureRecognizer.enabled = NO;
        _jrcTabletGrant = [self jrcTabletGrant];
        if (!_jrcTabletGrant || [_streamView jrcTabletFault]) _jrcTablet.on = NO;
    }
    if (!_jrcTablet.on) {
        _jrcTabletGrant = nil;
        _scrollView.scrollEnabled = YES;
        _scrollView.pinchGestureRecognizer.enabled = YES;
    }
    [_streamView jrcSetTabletRoute:_jrcTabletGrant];
    [self jrcRefreshTablet];
}
