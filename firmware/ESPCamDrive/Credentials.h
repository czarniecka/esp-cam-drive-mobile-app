#pragma once
#include <cstring>
#include <cctype>

inline bool validCredentials(const char *ssid, const char *password, bool open) {
  const size_t ssidSize = std::strlen(ssid), passwordSize = std::strlen(password);
  if (ssidSize < 1 || ssidSize > 32) return false;
  if (open) return passwordSize == 0;
  if (passwordSize >= 8 && passwordSize <= 63) return true;
  if (passwordSize != 64) return false;
  for (size_t i = 0; i < passwordSize; i++) {
    if (!std::isxdigit(static_cast<unsigned char>(password[i]))) return false;
  }
  return true;
}
