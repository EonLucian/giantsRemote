// Only the foreground workbench initiates interactive login. Neither peer
// requests nor restoring a previous login may open the browser.
- (void)jrcOpenNetworkLogin:(NSString *)url {
    NSURLComponents *parts = [NSURLComponents componentsWithString:url];
    if (!GRUseEmbedded() || ![parts.scheme isEqual:@"https"] || ![parts.host isEqual:@"login.tailscale.com"] ||
        parts.user || parts.password || parts.port || parts.query || parts.fragment ||
        !JRCMatches(parts.path,@"\\A/a/[A-Za-z0-9_-]{6,128}\\z")) return;
    [UIApplication.sharedApplication openURL:parts.URL options:@{} completionHandler:nil];
}

- (void)jrcNetworkOptions {
    if (_selectedHost || _background || _jrcSigningOut || self.presentedViewController) return;
    NSDictionary *state=GRNetworkSnapshot(NO);
    NSString *text=[state[@"state"] isEqual:@"running"] ?
        [NSString stringWithFormat:@"本机地址  %@\n只连接同一 Tailscale 用户的设备。网络由 giantsRemote 管理，无需安装独立客户端。",state[@"ip"]] : GRNetworkTitle();
    [self jrcAccountMessage:text];
}
