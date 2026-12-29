"""Apply the same negotiated link feedback to both pinned Common C revisions."""
from pathlib import Path


def apply(control, video, inputs):
    def replace(text, anchor, value, count=1):
        if text.count(anchor) != count:
            raise ValueError(f'Unexpected Common C feedback anchor: {anchor}')
        return text.replace(anchor, value)

    shared = Path(__file__).with_name('JavaRemoteFeedback.inc').read_text(encoding='utf-8')
    anchor = 'int initializeControlStream(void) {'
    control = replace(control, anchor, shared + '\n' + anchor + '\n    jrResetFeedback();')
    anchor = '            // Process HDR data immediately to update global HDR enabled state and HDR metadata.'
    control = replace(control, anchor, '''            if (ctlHdr->type == 0x4a76 && jrSupportsFeedback()) {
                if (packetLength == (int)sizeof(*ctlHdr) + 8)
                    jrReadFeedback((const uint8_t*)(ctlHdr + 1));
                free(ctlHdr);
                continue;
            }

''' + anchor)
    anchor = '            // For Sunshine servers, send the more detailed per-frame FEC messages'
    control = replace(control, anchor, '''            // Keep measurement off the main/UI thread. New reports supersede old reports.
            if (jrSupportsFeedback()) {
                uint8_t sample[32];
                if (jrBuildFeedback(sample)) {
                    sendMessageEnet(0x4a75, sizeof(sample), sample, CTRL_CHANNEL_GENERIC,
                                    ENET_PACKET_FLAG_UNSEQUENCED, false);
                }
            }
''' + anchor)

    anchor = 'void RtpvInitializeQueue(PRTP_VIDEO_QUEUE queue) {'
    video = replace(video, anchor, 'extern void jrAccountVideo(uint32_t bytes, uint32_t repaired, uint32_t failed);\n' + anchor)
    anchor = '    newEntry->packet = packet;'
    video = replace(video, anchor, '''    // After duplicate rejection, excluding parity and reconstructed packets.
    if (!isFecRecovery && !isParity) jrAccountVideo((uint32_t)length, 0, 0);
''' + anchor)
    # A blackout can erase every shard of a frame. There is no FEC failure
    # callback for such frames. Account for the gap after stale rejection,
    # counting the previous partial frame once even if its last block failed.
    anchor = '    // Reinitialize the queue if it\'s empty after a frame delivery or'
    video = replace(video, anchor, '''    const uint32_t jrSkipped = nvPacket->frameIndex - queue->currentFrameNumber;
    if (jrSkipped && jrSkipped <= 720u) jrAccountVideo(0, 0, jrSkipped);
''' + anchor)
    anchor = '        if (queue->pendingFecBlockList.count != 0) {'
    video = replace(video, anchor, anchor + '\n            if (!jrSkipped) jrAccountVideo(0, 0, 1);')
    anchor = '        if (fecCurrentBlockNumber != expectedFecBlockNumber) {'
    video = replace(video, anchor, anchor + '\n            jrAccountVideo(0, 0, 1);')
    anchor = '        if (reconstructFrame(queue) == 0) {'
    video = replace(video, anchor, anchor + '''
            if (queue->bufferDataPackets > queue->receivedDataPackets)
                jrAccountVideo(0, queue->bufferDataPackets - queue->receivedDataPackets, 0);''')

    # Never reorder clicks relative to motion. Skip the motion batching sleep
    # if there is a following input, and flush reliable transitions immediately.
    anchor = 'if (now < lastMousePacketTime + MOUSE_BATCHING_INTERVAL_MS) {'
    inputs = replace(inputs, anchor, 'if (now < lastMousePacketTime + MOUSE_BATCHING_INTERVAL_MS && '
                     'LbqGetItemCount(&packetQueue) == 0) {', 2)
    anchor = '    if (encryptedControlStream) {\n        err = (SOCK_RET)sendInputPacketOnControlStream'
    inputs = replace(inputs, anchor, '''    if (encryptedControlStream) {
        const bool flushTransition = IS_SUNSHINE() && (holder->enetPacketFlags & ENET_PACKET_FLAG_RELIABLE) &&
            holder->packet.header.magic != LE32(UTF8_TEXT_EVENT_MAGIC) &&
            holder->packet.header.magic != LE32(MOUSE_MOVE_ABS_MAGIC) &&
            holder->packet.header.magic != LE32(MOUSE_MOVE_REL_MAGIC_GEN5);
        err = (SOCK_RET)sendInputPacketOnControlStream''')
    anchor = '                                                        holder->enetPacketFlags,\n                                                        '
    tail = 'moreData || LbqGetItemCount(&packetQueue) > 0' if anchor + 'moreData ||' in inputs else 'moreData'
    inputs = replace(inputs, anchor + tail + ');', anchor + '!flushTransition && (' + tail + '));')
    return control, video, inputs
