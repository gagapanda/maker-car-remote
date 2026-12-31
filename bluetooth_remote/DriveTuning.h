#pragma once

#include <EEPROM.h>
#include <stdint.h>

namespace tuning {

struct Settings {
  uint8_t minPwm;
  int8_t leftTrim;
  int8_t rightTrim;
  int8_t leftTurnOffset;
  int8_t rightTurnOffset;
};

constexpr Settings DEFAULT_SETTINGS{100, 0, 0, 0, 0};
constexpr int MIN_PWM = 80;
constexpr int MAX_PWM = 150;
constexpr int MAX_TRIM = 40;
constexpr int MAX_TURN_OFFSET = 15;

inline bool sameSettings(const Settings &a, const Settings &b) {
  return a.minPwm == b.minPwm && a.leftTrim == b.leftTrim &&
         a.rightTrim == b.rightTrim && a.leftTurnOffset == b.leftTurnOffset &&
         a.rightTurnOffset == b.rightTurnOffset;
}

class Storage {
 public:
  void load() {
    Record first{}, second{};
    const bool firstValid = readSlot(0, first);
    const bool secondValid = readSlot(1, second);
    const uint8_t difference = static_cast<uint8_t>(second.sequence - first.sequence);
    if (secondValid && (!firstValid || (difference != 0 && difference < 128))) {
      accept(1, second);
    } else if (firstValid) {
      accept(0, first);
    } else {
      slot = -1;
      sequence = 0;
      settings = DEFAULT_SETTINGS;
    }
  }

  const Settings &saved() const { return settings; }
  bool hasSaved(const Settings &value) const {
    return slot >= 0 && sameSettings(settings, value);
  }

  bool save(const Settings &value) {
    if (hasSaved(value)) return true;
    const uint8_t nextSlot = slot == 0 ? 1 : 0;
    const uint8_t nextSequence = static_cast<uint8_t>(sequence + 1);
    const uint8_t payload[] = {nextSequence, value.minPwm,
                               static_cast<uint8_t>(value.leftTrim + MAX_TRIM),
                               static_cast<uint8_t>(value.rightTrim + MAX_TRIM),
                               static_cast<uint8_t>(value.leftTurnOffset + MAX_TURN_OFFSET),
                               static_cast<uint8_t>(value.rightTurnOffset + MAX_TURN_OFFSET)};
    const uint16_t checksum = crc(payload, sizeof(payload));
    const int address = nextSlot * SLOT_SIZE;
    // Invalidate this slot until all bytes of the new record are written.
    EEPROM.update(address, 0);
    for (uint8_t i = 0; i < LEGACY_SIZE; ++i) EEPROM.update(address + 1 + i, payload[i]);
    EEPROM.update(RIGHT_OFFSET_BASE + nextSlot, payload[LEGACY_SIZE]);
    EEPROM.update(address + 6, static_cast<uint8_t>(checksum));
    EEPROM.update(address + 7, static_cast<uint8_t>(checksum >> 8));
    EEPROM.update(address, RECORD_VERSION);

    Record readback{};
    if (!readSlot(nextSlot, readback) || readback.sequence != nextSequence ||
        !sameSettings(readback.settings, value)) return false;
    accept(nextSlot, readback);
    return true;
  }

 private:
  struct Record {
    uint8_t sequence;
    Settings settings;
  };

  static constexpr int SLOT_SIZE = 8;
  // Keep the original slots at 0 and 8. Each has an independent extension
  // byte at 16 or 17, so migrating one can never overwrite the other.
  static constexpr int RIGHT_OFFSET_BASE = 2 * SLOT_SIZE;
  static constexpr uint8_t LEGACY_SIZE = 5;
  static constexpr uint8_t LEGACY_VERSION = 0xA1;
  static constexpr uint8_t RECORD_VERSION = 0xA2;
  int8_t slot = -1;
  uint8_t sequence = 0;
  Settings settings = DEFAULT_SETTINGS;

  static uint16_t crc(const uint8_t *payload, uint8_t count) {
    uint16_t value = 0xFFFF;
    for (uint8_t i = 0; i < count; ++i) {
      value ^= payload[i];
      for (uint8_t bit = 0; bit < 8; ++bit) {
        value = (value & 1) ? (value >> 1) ^ 0xA001 : value >> 1;
      }
    }
    return value;
  }

  static bool readSlot(uint8_t index, Record &record) {
    const int address = index * SLOT_SIZE;
    const uint8_t version = EEPROM.read(address);
    if (version != LEGACY_VERSION && version != RECORD_VERSION) return false;
    uint8_t payload[LEGACY_SIZE + 1];
    for (uint8_t i = 0; i < LEGACY_SIZE; ++i) payload[i] = EEPROM.read(address + 1 + i);
    payload[5] = version == LEGACY_VERSION ? payload[4] : EEPROM.read(RIGHT_OFFSET_BASE + index);
    const uint16_t low = EEPROM.read(address + 6);
    const uint16_t high = EEPROM.read(address + 7);
    if (crc(payload, version == LEGACY_VERSION ? LEGACY_SIZE : sizeof(payload)) != (low | (high << 8)) ||
        payload[1] < MIN_PWM ||
        payload[1] > MAX_PWM || payload[2] > 2 * MAX_TRIM || payload[3] > 2 * MAX_TRIM ||
        payload[4] > 2 * MAX_TURN_OFFSET || payload[5] > 2 * MAX_TURN_OFFSET) return false;
    record = {payload[0], {payload[1], static_cast<int8_t>(payload[2] - MAX_TRIM),
                          static_cast<int8_t>(payload[3] - MAX_TRIM),
                          static_cast<int8_t>(payload[4] - MAX_TURN_OFFSET),
                          static_cast<int8_t>(payload[5] - MAX_TURN_OFFSET)}};
    return true;
  }

  void accept(uint8_t index, const Record &record) {
    slot = index;
    sequence = record.sequence;
    settings = record.settings;
  }
};

}  // namespace tuning
