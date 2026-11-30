#include "../ESPCamDrive/Credentials.h"
#include <cassert>
#include <string>

int main() {
  assert(validCredentials("dom", "12345678", false));
  assert(!validCredentials("dom", "1234567", false));
  assert(validCredentials("dom", "", true));
  assert(!validCredentials("dom", "", false));
  assert(!validCredentials("dom", "password", true));
  assert(!validCredentials("", "password", false));
  assert(validCredentials(std::string(32, 'x').c_str(), "password", false));
  assert(!validCredentials(std::string(33, 'x').c_str(), "password", false));
  assert(validCredentials("zażółć", "12345678", false));
  assert(validCredentials("dom", std::string(63, 'x').c_str(), false));
  assert(validCredentials("dom", std::string(64, 'a').c_str(), false));
  assert(!validCredentials("dom", std::string(64, 'z').c_str(), false));
  assert(!validCredentials("dom", std::string(65, 'a').c_str(), false));
}
