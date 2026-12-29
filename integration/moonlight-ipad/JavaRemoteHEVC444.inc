#import <VideoToolbox/VideoToolbox.h>
#import <Foundation/Foundation.h>

// One original synthetic solid-color HEVC range-extension IDR. A codec-wide
// HEVC check alone also succeeds on devices limited to 4:2:0. Confirm actual
// hardware decode and full-resolution chroma output without using host data.
// Generated with FFmpeg 7.1 libx265: color=c=0x3c5d7a:size=2560x1440:rate=60,
// format=yuv444p, main444-8, bt709, preset fast, info=0, repeat-headers=1,
// pools=2,frame-threads=1,no-scenecut=1,crf=32. VPS/SPS/PPS then one length-prefixed slice.
static NSData *GR444Sample(void) {
    return [[NSData alloc] initWithBase64EncodedString:
        @"QAEMAf//BAgAAAMAnggAAAMAAJaVmAlCAQEECAAAAwCeCAAAAwAAlpAAKAQAtCyys0kmV4C1AgIBBAAAAwAEAAAD"
        @"APAgRAHBcoYMRiQAAAOAKAGvDkLm0qoonmmmllkkkkkkkkkkkjj79oC/70Qxdo8yuUiVsG2FgNdOgAAAAwAAAwAA"
        @"AwAAAwAAAwAAAwAAAwAAAwAAAwAAAwADtqkBsBrEiiQAAAMAAAMAAAMAAAMAAAMAAAMAAAMAAAMAAAMAAAMAAAMA"
        @"LWCTF+pQAAADAAADAAADAAADAAADAAADAAADAAADAAADAAADAAADAABEQIcAAAMAAAMAAAMAAAMAAAMAAAMAAAMA"
        @"AAMAAAMAAAMAAAMAAAMAAOmAAAADAAADAAADAAADAAADAAADAAADAAADAAADAAADAAADAAADAAAtoAAAAwAAAwAA"
        @"AwAAAwAAAwAAAwAAAwAAAwAAAwAAAwAAAwAAAwAERAAAAwAAAwAAAwAAAwAAAwAAAwAAAwAAAwAAAwAAAwAAAwAA"
        @"AwAf4AAAAwAAAwAAAwAAAwAAAwAAAwAAAwAAAwAAAwAAAwAAAwAAAwBsQAAAAwAAAwAAAwAAAwAAAwAAAwAAAwAA"
        @"AwAAAwAAAwAAAwAAAwEZAAADAAADAAADAAADAAADAAADAAADAAADAAADAAADAAADAAADAnoAAAMAAAMAAAMAAAMA"
        @"AAMAAAMAAAMAAAMAAAMAAAMAAAMAAAVsAAADAAADAAADAAADAAADAAADAAADAAADAAADAAADAAADAAAIiAAAAwAA"
        @"AwAAAwAAAwAAAwAAAwAAAwAAAwAAAwAAAwAAAwAAELAAAAMAAAMAAAMAAAMAAAMAAAMAAAMAAAMAAAMAAAMAAAMA"
        @"ABoQAAADAAADAAADAAADAAADAAADAAADAAADAAADAAADAAADAAAloAAAAwAAAwAAAwAAAwAAAwAAAwAAAwAAAwAA"
        @"AwAAAwAAAwAANWAAAAMAAAMAAAMAAAMAAAMAAAMAAAMAAAMAAAMAAAMAAAMAAEtAAAADAAADAAADAAADAAADAAAD"
        @"AAADAAADAAADAAADAAADAABmwAAAAwAAAwAAAwAAAwAAAwAAAwAAAwAAAwAAAwAAAwAAAwAAiYAAAAMAAAMAAAMA"
        @"AAMAAAMAAAMAAAMAAAMAAAMAAAMAAAMAAKyAAAADAAADAAADAAADAAADAAADAAADAAADAAADAAADAAADAADcgAAA"
        @"AwAAAwAAAwAAAwAAAwAAAwAAAwAAAwAAAwAAAwAAAwABCwAAAwAAAwAAAwAAAwAAAwAA3IA="
        options:0];
}

static CMVideoFormatDescriptionRef GRCreate444Description(NSData *data) CF_RETURNS_RETAINED {
    const uint8_t *bytes=data.bytes;
    if (data.length != 977 || !bytes || bytes[0]!=64 || bytes[23]!=66 ||
        bytes[69]!=68 || bytes[81]!=40) return NULL;
    const size_t sizes[]={23,46,8};
    const uint8_t *sets[]={bytes,bytes+23,bytes+69};
    CMVideoFormatDescriptionRef format=NULL;
    if (CMVideoFormatDescriptionCreateFromHEVCParameterSets(kCFAllocatorDefault,3,sets,sizes,4,NULL,&format)!=noErr)
        return NULL;
    CMVideoDimensions dimensions=CMVideoFormatDescriptionGetDimensions(format);
    if (dimensions.width==2560 && dimensions.height==1440) return format;
    CFRelease(format);
    return NULL;
}

static BOOL GRFullChroma(OSType pixel) {
    switch (pixel) {
        case kCVPixelFormatType_444YpCbCr8BiPlanarVideoRange:
        case kCVPixelFormatType_444YpCbCr8BiPlanarFullRange:
        case kCVPixelFormatType_444YpCbCr10BiPlanarVideoRange:
        case kCVPixelFormatType_444YpCbCr10BiPlanarFullRange:
        case kCVPixelFormatType_444YpCbCr8:
        case kCVPixelFormatType_444YpCbCr10:
            return YES;
        default: return NO;
    }
}

static BOOL GRProbe444(void) {
    if (@available(iOS 17.0, macOS 14.0, *)) {
        if (!VTIsHardwareDecodeSupported(kCMVideoCodecType_HEVC)) return NO;
        NSData *data=GR444Sample();
        CMVideoFormatDescriptionRef format=GRCreate444Description(data);
        if (!format) return NO;
        VTDecompressionSessionRef decoder=NULL;
        CMSampleBufferRef sample=NULL;
        CMBlockBufferRef block=NULL;
        CFTypeRef usingHardware=NULL;
        __block BOOL full=NO;
        BOOL passed=NO;
        const size_t length=data.length-77;
        NSDictionary *spec=@{(__bridge NSString *)kVTVideoDecoderSpecification_RequireHardwareAcceleratedVideoDecoder:@YES};
        do {
            if (VTDecompressionSessionCreate(NULL,format,(__bridge CFDictionaryRef)spec,NULL,NULL,&decoder)!=noErr) break;
            if (CMBlockBufferCreateWithMemoryBlock(NULL,NULL,length,kCFAllocatorDefault,NULL,0,length,0,&block)!=noErr) break;
            if (CMBlockBufferReplaceDataBytes((const uint8_t *)data.bytes+77,block,0,length)!=noErr) break;
            if (CMSampleBufferCreateReady(NULL,block,format,1,0,NULL,1,&length,&sample)!=noErr) break;
            // No asynchronous flag. Finish outstanding work before releasing the session.
            OSStatus result=VTDecompressionSessionDecodeFrameWithOutputHandler(decoder,sample,0,NULL,
                ^(OSStatus status, VTDecodeInfoFlags flags, CVImageBufferRef image, CMTime pts, CMTime duration) {
                    full = status==noErr && !(flags & kVTDecodeInfo_FrameDropped) && image &&
                        CVPixelBufferGetWidth(image)==2560 && CVPixelBufferGetHeight(image)==1440 &&
                        GRFullChroma(CVPixelBufferGetPixelFormatType(image));
                });
            if (result!=noErr || VTDecompressionSessionWaitForAsynchronousFrames(decoder)!=noErr || !full) break;
            if (VTSessionCopyProperty(decoder,kVTDecompressionPropertyKey_UsingHardwareAcceleratedVideoDecoder,
                                      NULL,&usingHardware)!=noErr) break;
            passed=usingHardware && CFEqual(usingHardware,kCFBooleanTrue);
        } while(0);
        if (decoder) { VTDecompressionSessionInvalidate(decoder); CFRelease(decoder); }
        if (usingHardware) CFRelease(usingHardware);
        if (sample) CFRelease(sample);
        if (block) CFRelease(block);
        CFRelease(format);
        return passed;
    }
    return NO;
}

BOOL GRHardware444Available(void) {
    // Called on a background queue by the settings page or stream manager.
    // Do not reserve another live decoder or retry the probe on every reconnect.
    static dispatch_once_t once;
    static BOOL result;
    dispatch_once(&once, ^{ result=GRProbe444(); });
    return result;
}
