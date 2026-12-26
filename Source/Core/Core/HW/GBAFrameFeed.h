// Copyright 2026 Dolphin Emulator Project
// SPDX-License-Identifier: GPL-2.0-or-later

#pragma once

#include <array>
#include <condition_variable>
#include <cstddef>
#include <memory>
#include <mutex>
#include <span>
#include <thread>
#include <vector>

#include "Common/CommonTypes.h"

namespace HW::GBA
{
// Streams the screens of the integrated GBAs to an external viewer, such as a phone that stands
// in for the GBA, over a local TCP connection.
//
// Frames are converted to RGB565 on the GBA thread and handed to a background thread, so
// emulation never waits on the network. If the viewer falls behind, older frames are replaced
// by newer ones. While no viewer is connected, frames are not converted at all.
//
// The DOLPHIN_GBA_FEED environment variable sets where frames go ("a.b.c.d:port", default
// 127.0.0.1:47110), and "off" disables the feed.
//
// Wire format, little endian. Every message starts with a 16-byte header:
//   0  4  magic "GBAF"
//   4  1  protocol version (1)
//   5  1  type (1 = frame, 2 = GBA stopped)
//   6  1  device number (0-3, GBA port 1-4)
//   7  1  pixel format (1 = RGB565 little endian, 0 for messages without pixels)
//   8  2  width
//  10  2  height
//  12  4  payload size in bytes
// A frame's payload is width * height pixels, row by row.
class FrameFeed final
{
public:
  static constexpr int MAX_DEVICES = 4;
  static constexpr u16 DEFAULT_PORT = 47110;

  // Returns the feed shared by all GBAs, starting it if needed, or nullptr if it is disabled.
  static std::shared_ptr<FrameFeed> Acquire();

  FrameFeed(const FrameFeed&) = delete;
  FrameFeed& operator=(const FrameFeed&) = delete;
  ~FrameFeed();

  // Called by a GBA core when it finishes a frame. Safe to call from any thread.
  void PushFrame(int device_number, u32 width, u32 height, std::span<const u32> pixels);
  // Tells the viewer that a GBA was disconnected or emulation stopped.
  void DeviceStopped(int device_number);

private:
  FrameFeed(std::array<u8, 4> address, u16 port);

  struct Slot
  {
    std::vector<u8> frame;
    u32 width = 0;
    u32 height = 0;
    bool frame_pending = false;
    bool stop_pending = false;
  };

  void ThreadLoop();
  bool HasPendingLocked() const;
  // Moves the next pending message of a slot into m_packet. Requires m_mutex.
  bool TakePacketLocked();

  const std::array<u8, 4> m_address;
  const u16 m_port;

  std::mutex m_mutex;
  std::condition_variable m_cv;
  std::array<Slot, MAX_DEVICES> m_slots{};
  std::size_t m_next_slot = 0;
  bool m_running = true;
  bool m_connected = false;

  // Owned by the feed thread.
  std::vector<u8> m_packet;

  std::thread m_thread;
};
}  // namespace HW::GBA
