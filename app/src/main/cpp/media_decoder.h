#pragma once
#include <memory>

#include "nd/decoder.h"

// M4A (AAC/ALAC), raw AAC and Opus through the phone's MediaCodec. The fd is borrowed (it is dup'ed);
// returns nullptr when the file has no audio track the phone can decode.
std::unique_ptr<nd::Decoder> openMediaDecoder(int fd);
