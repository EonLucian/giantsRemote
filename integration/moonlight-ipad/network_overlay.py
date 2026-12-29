"""Connect the four Moonlight transports to an optional app-scoped Tailscale node."""
from pathlib import Path

HERE = Path(__file__).resolve().parent

def apply(files, edit, git, source):
    files['Limelight/JavaRemoteNetwork.h'] = (HERE / 'JavaRemoteNetwork.h').read_text(encoding='utf-8')
    for name in ['JavaRemoteNetwork.inc', 'JavaRemoteNetworkUI.inc']:
        files['Limelight/ViewControllers/' + name] = (HERE / name).read_text(encoding='utf-8')
    files['Limelight/ViewControllers/JavaRemoteAccountProtocol.inc'] += '\n' + (
        HERE/'verification/JavaRemoteNetworkFixture.inc').read_text(encoding='utf-8')
    files['giants-network/network_sim.go'] = (HERE/'verification/network_sim.go').read_text(encoding='utf-8')
    for name in ['Network/HttpManager.m', 'Stream/Connection.m', 'ViewControllers/StreamFrameViewController.m']:
        key = 'Limelight/' + name
        files[key] = '#import "../JavaRemoteNetwork.h"\n' + files[key]
    http = 'Limelight/Network/HttpManager.m'
    edit(http, '    NSURLSession* urlSession = [NSURLSession sessionWithConfiguration:[NSURLSessionConfiguration ephemeralSessionConfiguration] delegate:self delegateQueue:nil];',
         '''    NSURLSessionConfiguration *jrTransport = NSURLSessionConfiguration.ephemeralSessionConfiguration;
    if (!GRConfigureSession(jrTransport,request.request.URL)) {
        request.response.statusCode = EHOSTUNREACH;
        request.response.statusMessage = @"内置网络暂时不可用，请检查异地连接。";
        return;
    }
    NSURLSession* urlSession = [NSURLSession sessionWithConfiguration:jrTransport delegate:self delegateQueue:nil];''')
    edit('Limelight/Stream/Connection.m','    if ([Utils isActiveNetworkVPN]) {',
         '    if (GRUseEmbedded() || [Utils isActiveNetworkVPN]) {')

    repo = 'moonlight-common/moonlight-common-c'
    prefix = repo + '/src/'
    files[prefix+'JavaRemoteTransport.h'] = (HERE/'JavaRemoteTransport.h').read_text(encoding='utf-8')
    for name in ['Connection.c','RtspConnection.c','AudioStream.c','VideoStream.c','ControlStream.c']:
        key = prefix+name
        if key not in files:
            files[key] = git(source/repo, 'show', 'HEAD:src/'+name).replace('\r\n','\n')
        files[key] = '#include "JavaRemoteTransport.h"\n' + files[key]
    edit(prefix+'Connection.c', '    if (RtspPortNumber != 48010) {',
        '''    if (GRUseEmbedded()) {
        struct sockaddr_in local = {0};
        local.sin_family = AF_INET;
        local.sin_len = sizeof(local);
        local.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
        memset(&RemoteAddr,0,sizeof(RemoteAddr));
        memcpy(&RemoteAddr,&local,sizeof(local));
        AddrLen = sizeof(local);
        err = GRGoBegin(serverInfo->address,RtspPortNumber) ? 0 : EHOSTUNREACH;
    }
    else if (RtspPortNumber != 48010) {''')
    edit(prefix+'RtspConnection.c', '        sock = connectTcpSocket(&RemoteAddr, AddrLen, RtspPortNumber, RTSP_CONNECT_TIMEOUT_SEC);',
        '''        sock = GRUseEmbedded() ? GRLocalRTSP()
            : connectTcpSocket(&RemoteAddr, AddrLen, RtspPortNumber, RTSP_CONNECT_TIMEOUT_SEC);''')
    edit(prefix+'AudioStream.c', '    // We may receive audio before our threads are started, but that\'s okay. We\'ll',
        '''    if (GRUseEmbedded()) {
        int local = GRLocalDatagram(rtpSocket,AudioPortNumber);
        if (!local) { closeSocket(rtpSocket); rtpSocket=INVALID_SOCKET; return EHOSTUNREACH; }
        AudioPortNumber = (uint16_t)local;
    }
    // We may receive audio before our threads are started, but that's okay. We'll''')
    edit(prefix+'VideoStream.c', '    VideoCallbacks.start();',
        '''    if (GRUseEmbedded()) {
        int local = GRLocalDatagram(rtpSocket,VideoPortNumber);
        if (!local) { closeSocket(rtpSocket); rtpSocket=INVALID_SOCKET; VideoCallbacks.cleanup(); return EHOSTUNREACH; }
        VideoPortNumber = (uint16_t)local;
    }
    VideoCallbacks.start();''')
    edit(prefix+'ControlStream.c', '        client->intercept = ignoreDisconnectIntercept;',
        '''        if (GRUseEmbedded()) {
            int local = GRLocalDatagram(client->socket,ControlPortNumber);
            if (!local) { stopping=true; enet_host_destroy(client); client=NULL; return -1; }
            enet_address_set_port(&remoteAddress,(uint16_t)local);
        }
        client->intercept = ignoreDisconnectIntercept;''')

    for name in ['go.mod','go.sum','apple.go','owner.go','media.go','node.go','node_test.go','build.sh','notices.py']:
        files['giants-network/'+name] = (HERE/'tailnet'/name).read_text(encoding='utf-8')
