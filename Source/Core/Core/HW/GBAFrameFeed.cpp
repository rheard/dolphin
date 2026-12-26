// Copyright 2026 Dolphin Emulator Project
// SPDX-License-Identifier: GPL-2.0-or-later

#include "Core/HW/GBAFrameFeed.h"

#include <charconv>
#include <chrono>
#include <cstdlib>
#include <cstring>
#include <optional>
#include <string_view>
#include <system_error>
#include <utility>

#include <SFML/Network.hpp>

#include "Common/Logging/Log.h"
#include "Common/Thread.h"

namespace HW::GBA
{
namespace
{
constexpr std::array<u8, 4> MAGIC{'G', 'B', 'A', 'F'};
constexpr u8 PROTOCOL_VERSION = 1;
constexpr u8 TYPE_FRAME = 1;
constexpr u8 TYPE_STOPPED = 2;
constexpr u8 FORMAT_RGB565 = 1;
constexpr std::size_t HEADER_SIZE = 16;

constexpr auto RECONNECT_INTERVAL = std::chrono::seconds{2};
constexpr std::int32_t CONNECT_TIMEOUT_MS = 500;
constexpr auto SEND_TIMEOUT = std::chrono::milliseconds{2000};
constexpr auto STOP_SEND_TIMEOUT = std::chrono::milliseconds{200};

struct FeedAddress
{
  std::array<u8, 4> ip{127, 0, 0, 1};
  u16 port = FrameFeed::DEFAULT_PORT;
};

// Parses "a.b.c.d", "a.b.c.d:port" or ":port". An empty string gives the default address.
std::optional<FeedAddress> ParseFeedAddress(std::string_view text)
{
  FeedAddress result;
  const std::size_t colon = text.find(':');
  std::string_view ip_text = text.substr(0, colon);

  if (colon != std::string_view::npos)
  {
    const std::string_view port_text = text.substr(colon + 1);
    unsigned int port = 0;
    const char* const port_end = port_text.data() + port_text.size();
    const auto [ptr, error] = std::from_chars(port_text.data(), port_end, port);
    if (error != std::errc{} || ptr != port_end || port == 0 || port > 0xffff)
      return std::nullopt;
    result.port = static_cast<u16>(port);
  }

  if (ip_text.empty())
    return result;

  for (std::size_t i = 0; i < result.ip.size(); ++i)
  {
    const std::size_t dot = ip_text.find('.');
    if ((dot == std::string_view::npos) != (i == result.ip.size() - 1))
      return std::nullopt;

    const std::string_view part = ip_text.substr(0, dot);
    unsigned int value = 0;
    const char* const part_end = part.data() + part.size();
    const auto [ptr, error] = std::from_chars(part.data(), part_end, value);
    if (part.empty() || error != std::errc{} || ptr != part_end || value > 255)
      return std::nullopt;
    result.ip[i] = static_cast<u8>(value);

    if (dot != std::string_view::npos)
      ip_text.remove_prefix(dot + 1);
  }
  return result;
}

void WriteU16(u8* out, u16 value)
{
  out[0] = static_cast<u8>(value);
  out[1] = static_cast<u8>(value >> 8);
}

void WriteU32(u8* out, u32 value)
{
  for (int i = 0; i < 4; ++i)
    out[i] = static_cast<u8>(value >> (8 * i));
}

// mGBA renders XBGR8, 0x00BBGGRR in each u32 (see GBAWidget::SetVideoBuffer).
void ConvertToRGB565(std::span<const u32> pixels, std::vector<u8>& out)
{
  out.resize(pixels.size() * 2);
  u8* dst = out.data();
  for (const u32 pixel : pixels)
  {
    const u32 r = (pixel >> 3) & 0x1f;
    const u32 g = (pixel >> 10) & 0x3f;
    const u32 b = (pixel >> 19) & 0x1f;
    const u32 rgb565 = (r << 11) | (g << 5) | b;
    *dst++ = static_cast<u8>(rgb565);
    *dst++ = static_cast<u8>(rgb565 >> 8);
  }
}

// Sends everything on a non-blocking socket, giving up after the timeout so that a stalled
// viewer cannot hold the feed thread forever.
bool SendAll(sf::TcpSocket& socket, std::span<const u8> data, std::chrono::milliseconds timeout)
{
  const auto deadline = std::chrono::steady_clock::now() + timeout;
  std::size_t offset = 0;
  while (offset < data.size())
  {
    std::size_t sent = 0;
    const sf::Socket::Status status =
        socket.send(data.data() + offset, data.size() - offset, sent);
    offset += sent;
    if (status == sf::Socket::Status::Disconnected || status == sf::Socket::Status::Error)
      return false;
    if (offset < data.size())
    {
      if (std::chrono::steady_clock::now() >= deadline)
        return false;
      std::this_thread::sleep_for(std::chrono::milliseconds{1});
    }
  }
  return true;
}
}  // namespace

std::shared_ptr<FrameFeed> FrameFeed::Acquire()
{
  static std::mutex s_mutex;
  static std::weak_ptr<FrameFeed> s_feed;

  std::lock_guard lock(s_mutex);
  if (auto feed = s_feed.lock())
    return feed;

  const char* const setting = std::getenv("DOLPHIN_GBA_FEED");
  const std::string_view text = setting ? setting : "";
  if (text == "off" || text == "0")
    return nullptr;

  const std::optional<FeedAddress> address = ParseFeedAddress(text);
  if (!address)
  {
    WARN_LOG_FMT(CORE, "GBA frame feed: ignoring invalid DOLPHIN_GBA_FEED value \"{}\"", text);
    return nullptr;
  }

  std::shared_ptr<FrameFeed> feed(new FrameFeed(address->ip, address->port));
  s_feed = feed;
  return feed;
}

FrameFeed::FrameFeed(std::array<u8, 4> address, u16 port) : m_address(address), m_port(port)
{
  m_thread = std::thread(&FrameFeed::ThreadLoop, this);
}

FrameFeed::~FrameFeed()
{
  {
    std::lock_guard lock(m_mutex);
    m_running = false;
  }
  m_cv.notify_all();
  if (m_thread.joinable())
    m_thread.join();
}

void FrameFeed::PushFrame(int device_number, u32 width, u32 height, std::span<const u32> pixels)
{
  if (device_number < 0 || device_number >= MAX_DEVICES || width == 0 || height == 0 ||
      width > 0xffff || height > 0xffff)
  {
    return;
  }
  const std::size_t pixel_count = std::size_t{width} * height;
  if (pixels.size() < pixel_count)
    return;

  {
    std::lock_guard lock(m_mutex);
    if (!m_connected)
      return;
  }

  // Each GBA core runs on its own thread, so each gets its own conversion buffer. It is swapped
  // with the slot's buffer below, which avoids allocating on every frame.
  thread_local std::vector<u8> s_converted;
  ConvertToRGB565(pixels.first(pixel_count), s_converted);

  std::lock_guard lock(m_mutex);
  Slot& slot = m_slots[device_number];
  std::swap(slot.frame, s_converted);
  slot.width = width;
  slot.height = height;
  slot.frame_pending = true;
  slot.stop_pending = false;
  m_cv.notify_one();
}

void FrameFeed::DeviceStopped(int device_number)
{
  if (device_number < 0 || device_number >= MAX_DEVICES)
    return;

  std::lock_guard lock(m_mutex);
  if (!m_connected)
    return;

  Slot& slot = m_slots[device_number];
  slot.frame_pending = false;
  slot.stop_pending = true;
  m_cv.notify_one();
}

bool FrameFeed::HasPendingLocked() const
{
  for (const Slot& slot : m_slots)
  {
    if (slot.frame_pending || slot.stop_pending)
      return true;
  }
  return false;
}

bool FrameFeed::TakePacketLocked()
{
  for (std::size_t i = 0; i < m_slots.size(); ++i)
  {
    const std::size_t index = (m_next_slot + i) % m_slots.size();
    Slot& slot = m_slots[index];
    if (!slot.frame_pending && !slot.stop_pending)
      continue;

    const bool is_frame = slot.frame_pending;
    const std::size_t payload_size = is_frame ? slot.frame.size() : 0;
    m_packet.resize(HEADER_SIZE + payload_size);
    u8* const out = m_packet.data();
    std::memcpy(out, MAGIC.data(), MAGIC.size());
    out[4] = PROTOCOL_VERSION;
    out[5] = is_frame ? TYPE_FRAME : TYPE_STOPPED;
    out[6] = static_cast<u8>(index);
    out[7] = is_frame ? FORMAT_RGB565 : 0;
    WriteU16(out + 8, static_cast<u16>(is_frame ? slot.width : 0));
    WriteU16(out + 10, static_cast<u16>(is_frame ? slot.height : 0));
    WriteU32(out + 12, static_cast<u32>(payload_size));
    if (is_frame)
      std::memcpy(out + HEADER_SIZE, slot.frame.data(), payload_size);

    slot.frame_pending = false;
    slot.stop_pending = false;
    m_next_slot = index + 1;
    return true;
  }
  return false;
}

void FrameFeed::ThreadLoop()
{
  Common::SetCurrentThreadName("GBA Frame Feed");

  const sf::IpAddress address(m_address[0], m_address[1], m_address[2], m_address[3]);
  std::unique_ptr<sf::TcpSocket> socket;
  auto next_attempt = std::chrono::steady_clock::now();

  std::unique_lock lock(m_mutex);
  while (true)
  {
    if (!socket)
    {
      if (m_cv.wait_until(lock, next_attempt, [this] { return !m_running; }))
        break;

      // Connect without holding the lock, so GBA threads are never blocked by it.
      lock.unlock();
      auto new_socket = std::make_unique<sf::TcpSocket>();
      const bool connected =
          new_socket->connect(address, m_port, sf::milliseconds(CONNECT_TIMEOUT_MS)) ==
          sf::Socket::Status::Done;
      if (connected)
        new_socket->setBlocking(false);
      lock.lock();

      if (!connected)
      {
        next_attempt = std::chrono::steady_clock::now() + RECONNECT_INTERVAL;
        continue;
      }

      socket = std::move(new_socket);
      m_connected = true;
      NOTICE_LOG_FMT(CORE, "GBA frame feed: connected to {}:{}", address.toString(), m_port);
      continue;
    }

    m_cv.wait(lock, [this] { return !m_running || HasPendingLocked(); });
    // When stopping, anything still pending (such as a "GBA stopped" notice) is sent first.
    if (!TakePacketLocked())
      break;

    const auto timeout = m_running ? SEND_TIMEOUT : STOP_SEND_TIMEOUT;
    lock.unlock();
    const bool sent = SendAll(*socket, m_packet, timeout);
    lock.lock();

    if (!sent)
    {
      NOTICE_LOG_FMT(CORE, "GBA frame feed: viewer disconnected");
      socket.reset();
      m_connected = false;
      for (Slot& slot : m_slots)
      {
        slot.frame_pending = false;
        slot.stop_pending = false;
      }
      next_attempt = std::chrono::steady_clock::now() + RECONNECT_INTERVAL;
    }
  }
  m_connected = false;
}
}  // namespace HW::GBA
