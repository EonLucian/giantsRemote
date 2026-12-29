#pragma once
#import <Foundation/Foundation.h>

// Network mode is chosen locally. Embedded mode is fail-closed and only the
// app's own requests use it. No Tailscale keys leave the protected state store.
int GRUseEmbedded(void);
void GRGoEnd(void);
BOOL GRConfigureSession(NSURLSessionConfiguration *configuration, NSURL *destination);
NSString *GREmbeddedSource(NSString *address);
NSString *GRNetworkKind(NSString *endpoint);
NSString *GRNetworkLabel(NSString *endpoint);
void GRRememberNetwork(NSString *address, NSNumber *port, NSString *hint);
void GRWarmNetwork(NSString *endpoint);
NSDictionary *GRNetworkSnapshot(BOOL login);
NSString *GRNetworkTitle(void);
