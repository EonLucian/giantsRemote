#if !TARGET_OS_TV
- (void)jrcCancelTablet {
    JRPadReset(&jrTablet, JRPadTransmit);
}

- (void)jrcSetTabletRoute:(NSDictionary *)route {
    [self jrcCancelTablet];
    jrTabletRoute = [route copy];
    // A send failure is session-fatal for this optional route. Reconnect to retry.
}

- (BOOL)jrcTabletFault {
    return jrTablet.fault;
}

// Keep Pencil, physical mouse and other indirect events on their original paths.
// A failed grant consumes direct touches until the user explicitly turns off
// tablet mode. Never turn a half-finished gesture into a mouse click.
- (NSSet *)jrcFilterTablet:(NSSet *)touches action:(enum JRPadAction)action {
    if (!jrTabletRoute) return touches;
    BOOL valid = self.userInteractionEnabled && !jrTablet.fault &&
        [interactionDelegate respondsToSelector:@selector(jrcTabletGrant)] &&
        [jrTabletRoute isEqual:[interactionDelegate jrcTabletGrant]];
    if (!valid) {
        [self jrcCancelTablet];
        jrTablet.fault = true;
    }
    NSMutableSet *remaining = nil;
    for (UITouch *touch in touches) {
        if (touch.type != UITouchTypeDirect) continue;
        if (!remaining) remaining = [touches mutableCopy];
        [remaining removeObject:touch];
        if (!valid || jrTablet.fault) continue;
        UIView *area = self.superview;
        if (!area || !area.window || area.hidden) {
            [self jrcCancelTablet];
            jrTablet.fault = true;
            continue;
        }
        CGPoint p = [touch locationInView:area];
        CGRect b = area.bounds;
        JRPadStep(&jrTablet, (uintptr_t)(__bridge void *)touch, action,
                  p.x - b.origin.x, p.y - b.origin.y, b.size.width, b.size.height, JRPadTransmit);
    }
    return remaining ?: touches;
}
#endif
