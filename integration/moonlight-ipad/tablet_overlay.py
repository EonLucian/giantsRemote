"""Apply the optional native tablet route after upstream and desktop overlays."""
from pathlib import Path

HERE = Path(__file__).resolve().parent


def apply(files, edit):
    root = 'Limelight/ViewControllers/'
    ctrl = root + 'StreamFrameViewController.m'
    controls = root + 'JavaRemoteStreamControls.inc'
    client = root + 'JavaRemoteDesktopClient.inc'
    view = 'Limelight/Input/StreamView.m'
    header = 'Limelight/Input/StreamView.h'
    for folder, name in [('Input', 'JavaRemoteTablet.h'), ('Input', 'JavaRemoteTabletInput.inc'),
                         ('ViewControllers', 'JavaRemoteTabletControls.inc')]:
        files['Limelight/' + folder + '/' + name] = (HERE / name).read_text(encoding='utf-8')
    edit(client, '                JRLiveReport live;', '''                if ([result[@"nativeTouch"] isKindOfClass:NSDictionary.class])
                    report[@"nativeTouch"] = result[@"nativeTouch"];
                JRLiveReport live;''')
    edit(header, '- (void)jrcDidSendCopy;', '- (NSDictionary *)jrcTabletGrant;\n- (void)jrcDidSendCopy;')
    edit(header, '- (void)jrcSuspendInput;', '''- (void)jrcSuspendInput;
#if !TARGET_OS_TV
- (void)jrcSetTabletRoute:(NSDictionary *)route;
- (void)jrcCancelTablet;
- (BOOL)jrcTabletFault;
#endif''')
    edit(view, '#include <Limelight.h>', '''#include <Limelight.h>
#if !TARGET_OS_TV
#include "JavaRemoteTablet.h"
static int JRPadTransmit(enum JRPadAction action, uint32_t pointer, float x, float y) {
    const uint8_t events[] = { LI_TOUCH_EVENT_DOWN, LI_TOUCH_EVENT_MOVE, LI_TOUCH_EVENT_UP,
                               LI_TOUCH_EVENT_CANCEL, LI_TOUCH_EVENT_CANCEL_ALL };
    return LiSendTouchEvent(events[action], pointer, x, y, 0, 0, 0, LI_ROT_UNKNOWN);
}
#endif''')
    edit(view, '    BOOL jrPenDown;', '''    BOOL jrPenDown;
#if !TARGET_OS_TV
    JRPadState jrTablet;
    NSDictionary *jrTabletRoute;
#endif''')
    edit(view, '- (void)jrcSuspendInput {', '''#include "JavaRemoteTabletInput.inc"
- (void)jrcSuspendInput {
#if !TARGET_OS_TV
    [self jrcCancelTablet];
#endif''')
    # Preserve pre-existing shortcut handling in touchesBegan, but run the
    # normal UIKit input guard before processing direct contacts.
    for suffix, action in [('Began', 'Down'), ('Moved', 'Move'), ('Ended', 'Up'), ('Cancelled', 'Cancel')]:
        anchor = '- (void)touches' + suffix + ':(NSSet *)touches withEvent:(UIEvent *)event {'
        text = files[view]
        start = text.index(anchor)
        end = text.index('\n}', start)
        method = text[start:end]
        guard = '    if (!self.userInteractionEnabled) return;'
        if method.count(guard) != 1:
            raise ValueError('tablet overlay: unexpected guard ' + suffix)
        edit(view, method, method.replace(guard, guard + '''
#if !TARGET_OS_TV
    touches = [self jrcFilterTablet:touches action:JRPad''' + action + '''];
    if (!touches.count) return;
#endif'''))
    edit(ctrl, '#include "JavaRemoteDesktop.h"', '#include "JavaRemoteDesktop.h"\n#include "../Input/JavaRemoteTablet.h"')
    edit(ctrl, '    BOOL _jrcLayoutReady, _jrcRasterSafe;', '''    BOOL _jrcLayoutReady, _jrcRasterSafe;
    UISwitch *_jrcTablet;
    UILabel *_jrcTabletHint;
    NSDictionary *_jrcTabletGrant;
    BOOL _jrcTabletBlocked;''')
    edit(ctrl, '#include "JavaRemoteDesktop.inc"', '#include "JavaRemoteTabletControls.inc"\n#include "JavaRemoteDesktop.inc"')
    edit(root + 'JavaRemoteDesktop.inc', '- (void)jrcPositionDesktop {', '''- (void)jrcPositionDesktop {
    if (_jrcTablet.on) {
        [_streamView jrcCancelTablet];
        _jrcTabletBlocked = YES;
    }''')
    edit(controls, '    [self jrcUpdateLiveFormat:report];', '''    [self jrcUpdateLiveFormat:report];
    [self jrcRefreshTablet];''')
    edit(controls, '- (UIStackView *)jrcMorePage {', '''- (UIStackView *)jrcMorePage {
    _jrcTablet = [self jrcSwitch:@"平板触控" on:NO action:@selector(jrcToggleTablet)];
    _jrcTablet.enabled = NO;
    _jrcTabletHint = [self jrcLabel:@"等待主机确认原生触控能力。" style:UIFontTextStyleFootnote];''')
    edit(controls, '        _jrcDisplay, _jrcKeyboard,', '''        _jrcDisplay, _jrcKeyboard,
        [self jrcRow:@"平板触控" icon:@"jr-monitor" control:_jrcTablet], _jrcTabletHint,''')
    edit(controls, '三指轻点可切换键盘。', '鼠标模式下，三指轻点可切换键盘。')
