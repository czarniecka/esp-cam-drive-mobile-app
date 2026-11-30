// ESP32-CAM AI Thinker + ESP32-CAM-MB. Arduino-ESP32 3.x; no extra libraries.
// Camera pin mapping follows Espressif's CameraWebServer example (Apache-2.0):
// https://github.com/espressif/arduino-esp32/tree/master/libraries/ESP32/examples/Camera/CameraWebServer
#include <Arduino.h>
#include <WiFi.h>
#include <Preferences.h>
#include <ESPmDNS.h>
#include <esp_camera.h>
#include <esp_http_server.h>
#include <cJSON.h>
#include <atomic>
#include "Credentials.h"

// The camera is mounted upside down. Both flips together rotate the image 180 degrees.
// Set false when mounting the camera in its original orientation.
static constexpr bool ROTATE_IMAGE_180 = true;

static Preferences settings;
static String deviceId, hostname, savedSsid, savedPassword;
static String pendingSsid, pendingPassword, configId, configState = "none";
static String configError;
static bool configuring = false, wasConnected = false, mdnsStarted = false;
static uint32_t configStarted = 0;
static esp_err_t cameraError = ESP_FAIL;
static std::atomic<int> viewers{0};
static httpd_handle_t cameraServer = nullptr, streamServer = nullptr;
static char serialLine[1024];
static size_t serialLength = 0;
static bool discardLine = false;
static const char *PREFIX = "ESPCAM ";

static cJSON *reply(const char *type, const char *id) {
  cJSON *json = cJSON_CreateObject();
  cJSON_AddNumberToObject(json, "v", 1);
  cJSON_AddStringToObject(json, "id", id);
  cJSON_AddStringToObject(json, "type", type);
  cJSON_AddStringToObject(json, "device_id", deviceId.c_str());
  return json;
}

static void sendReply(cJSON *json) {
  char *text = cJSON_PrintUnformatted(json);
  if (text) {
    Serial.print(PREFIX);
    Serial.println(text);
    cJSON_free(text);
  }
  cJSON_Delete(json);
}

static void sendError(const char *id, const char *message) {
  cJSON *json = reply("error", id);
  cJSON_AddStringToObject(json, "message", message);
  sendReply(json);
}

static void addStatus(cJSON *json) {
  const bool connected = WiFi.status() == WL_CONNECTED;
  cJSON_AddStringToObject(json, "state", connected ? "connected" :
      (savedSsid.isEmpty() && !configuring ? "unconfigured" : "connecting"));
  cJSON_AddStringToObject(json, "ip", connected ? WiFi.localIP().toString().c_str() : "");
  cJSON_AddStringToObject(json, "ssid", connected ? WiFi.SSID().c_str() : "");
  cJSON_AddBoolToObject(json, "camera_ready", cameraError == ESP_OK);
  cJSON_AddNumberToObject(json, "camera_error", cameraError);
  cJSON_AddBoolToObject(json, "server_ready", cameraServer && streamServer);
  cJSON_AddStringToObject(json, "config_id", configId.c_str());
  cJSON_AddStringToObject(json, "config_state", configState.c_str());
  cJSON_AddStringToObject(json, "message", configError.c_str());
}

static esp_err_t capture(httpd_req_t *req) {
  if (cameraError != ESP_OK) return httpd_resp_send_err(req, HTTPD_500_INTERNAL_SERVER_ERROR, "Camera init failed");
  camera_fb_t *frame = esp_camera_fb_get();
  if (!frame) return httpd_resp_send_err(req, HTTPD_500_INTERNAL_SERVER_ERROR, "No camera frame");
  httpd_resp_set_type(req, "image/jpeg");
  httpd_resp_set_hdr(req, "Cache-Control", "no-store");
  esp_err_t result = httpd_resp_send(req, reinterpret_cast<const char *>(frame->buf), frame->len);
  esp_camera_fb_return(frame);
  return result;
}

static esp_err_t stream(httpd_req_t *req) {
  if (cameraError != ESP_OK) return httpd_resp_send_err(req, HTTPD_500_INTERNAL_SERVER_ERROR, "Camera init failed");
  viewers.fetch_add(1);
  httpd_resp_set_type(req, "multipart/x-mixed-replace;boundary=espcam-frame");
  httpd_resp_set_hdr(req, "Cache-Control", "no-store");
  esp_err_t result = ESP_OK;
  while (result == ESP_OK) {
    camera_fb_t *frame = esp_camera_fb_get();
    if (!frame) { result = ESP_FAIL; break; }
    char header[128];
    const int length = snprintf(header, sizeof(header),
        "\r\n--espcam-frame\r\nContent-Type: image/jpeg\r\nContent-Length: %u\r\n\r\n",
        static_cast<unsigned>(frame->len));
    result = httpd_resp_send_chunk(req, header, length);
    if (result == ESP_OK) result = httpd_resp_send_chunk(req, reinterpret_cast<const char *>(frame->buf), frame->len);
    esp_camera_fb_return(frame);
    // Yield to the USB setup/Wi-Fi tasks; all camera buffers are returned even on errors.
    delay(1);
  }
  viewers.fetch_sub(1);
  return result;
}

static esp_err_t statusPage(httpd_req_t *req) {
  cJSON *json = reply("status", "http");
  addStatus(json);
  char *text = cJSON_PrintUnformatted(json);
  httpd_resp_set_type(req, "application/json");
  httpd_resp_set_hdr(req, "Cache-Control", "no-store");
  esp_err_t result = text ? httpd_resp_sendstr(req, text) : ESP_FAIL;
  cJSON_free(text);
  cJSON_Delete(json);
  return result;
}

static void startServers() {
  httpd_config_t config = HTTPD_DEFAULT_CONFIG();
  config.stack_size = 8192;
  config.lru_purge_enable = true;
  config.send_wait_timeout = 5;
  if (httpd_start(&cameraServer, &config) == ESP_OK) {
    httpd_uri_t photo = {};
    photo.uri = "/capture"; photo.method = HTTP_GET; photo.handler = capture;
    httpd_register_uri_handler(cameraServer, &photo);
    httpd_uri_t status = {};
    status.uri = "/status"; status.method = HTTP_GET; status.handler = statusPage;
    httpd_register_uri_handler(cameraServer, &status);
  }
  config.server_port = 81;
  config.ctrl_port += 1;
  if (httpd_start(&streamServer, &config) == ESP_OK) {
    httpd_uri_t video = {};
    video.uri = "/stream"; video.method = HTTP_GET; video.handler = stream;
    httpd_register_uri_handler(streamServer, &video);
  }
}

static void initCamera() {
  camera_config_t config = {};
  config.ledc_channel = LEDC_CHANNEL_0;
  config.ledc_timer = LEDC_TIMER_0;
  config.pin_d0 = 5; config.pin_d1 = 18; config.pin_d2 = 19; config.pin_d3 = 21;
  config.pin_d4 = 36; config.pin_d5 = 39; config.pin_d6 = 34; config.pin_d7 = 35;
  config.pin_xclk = 0; config.pin_pclk = 22;
  config.pin_vsync = 25; config.pin_href = 23;
  config.pin_sccb_sda = 26; config.pin_sccb_scl = 27;
  config.pin_pwdn = 32; config.pin_reset = -1;
  config.xclk_freq_hz = 20000000;
  config.pixel_format = PIXFORMAT_JPEG;
  config.frame_size = psramFound() ? FRAMESIZE_VGA : FRAMESIZE_QVGA;
  config.jpeg_quality = 20; // Stronger compression reduces Wi-Fi traffic for detailed scenes.
  config.fb_count = psramFound() ? 2 : 1;
  config.fb_location = psramFound() ? CAMERA_FB_IN_PSRAM : CAMERA_FB_IN_DRAM;
  config.grab_mode = CAMERA_GRAB_LATEST;
  cameraError = esp_camera_init(&config);
  if (cameraError == ESP_OK && ROTATE_IMAGE_180) {
    sensor_t *sensor = esp_camera_sensor_get();
    // Toggle relative to the driver's defaults; rotate actual pixels for JPEG and MJPEG.
    if (!sensor || sensor->set_hmirror(sensor, !sensor->status.hmirror) != 0 ||
        sensor->set_vflip(sensor, !sensor->status.vflip) != 0) {
      cameraError = ESP_FAIL;
    }
  }
  // A camera failure must not prevent USB configuration/status diagnostics.
  pinMode(4, OUTPUT);
  digitalWrite(4, LOW);
}

static bool saveCredentials() {
  cJSON *json = cJSON_CreateObject();
  cJSON_AddStringToObject(json, "ssid", pendingSsid.c_str());
  cJSON_AddStringToObject(json, "password", pendingPassword.c_str());
  char *text = cJSON_PrintUnformatted(json);
  // One NVS value commits SSID and password together, including across power loss.
  const bool saved = text && settings.putString("wifi", text) > 0;
  cJSON_free(text);
  cJSON_Delete(json);
  return saved;
}

static void handleCommand(const char *line) {
  cJSON *json = cJSON_Parse(line);
  if (!json) return; // Ignore ROM boot messages/terminal noise, never echo credentials.
  cJSON *version = cJSON_GetObjectItemCaseSensitive(json, "v");
  cJSON *id = cJSON_GetObjectItemCaseSensitive(json, "id");
  cJSON *op = cJSON_GetObjectItemCaseSensitive(json, "op");
  if (!cJSON_IsNumber(version) || version->valuedouble != 1 || !cJSON_IsString(id) ||
      strlen(id->valuestring) > 64 || !cJSON_IsString(op)) { cJSON_Delete(json); return; }
  const char *requestId = id->valuestring;
  if (strcmp(op->valuestring, "hello") == 0 || strcmp(op->valuestring, "status") == 0) {
    cJSON *response = reply(strcmp(op->valuestring, "hello") == 0 ? "hello" : "status", requestId);
    cJSON_AddStringToObject(response, "model", "AI Thinker ESP32-CAM");
    addStatus(response);
    sendReply(response);
  } else if (strcmp(op->valuestring, "scan") == 0) {
    if (configuring || viewers.load() > 0) {
      sendError(requestId, "Zatrzymaj nagrywanie i poczekaj na zakonczenie konfiguracji");
    } else {
      const int count = WiFi.scanNetworks();
      if (count < 0) {
        sendError(requestId, "Nie udalo sie wyszukac sieci Wi-Fi");
      } else {
        cJSON *response = reply("networks", requestId);
        cJSON *networks = cJSON_AddArrayToObject(response, "networks");
        for (int i = 0; i < count && cJSON_GetArraySize(networks) < 20; i++) {
          String ssid = WiFi.SSID(i);
          if (ssid.isEmpty()) continue;
          cJSON *network = cJSON_CreateObject();
          cJSON_AddStringToObject(network, "ssid", ssid.c_str());
          cJSON_AddNumberToObject(network, "rssi", WiFi.RSSI(i));
          cJSON_AddBoolToObject(network, "secure", WiFi.encryptionType(i) != WIFI_AUTH_OPEN);
          cJSON_AddItemToArray(networks, network);
        }
        sendReply(response);
      }
      WiFi.scanDelete();
    }
  } else if (strcmp(op->valuestring, "wifi_config") == 0) {
    cJSON *ssid = cJSON_GetObjectItemCaseSensitive(json, "ssid");
    cJSON *password = cJSON_GetObjectItemCaseSensitive(json, "password");
    const bool open = cJSON_IsTrue(cJSON_GetObjectItemCaseSensitive(json, "open"));
    if (!cJSON_IsString(ssid) || !cJSON_IsString(password) ||
        !validCredentials(ssid->valuestring, password->valuestring, open)) {
      sendError(requestId, "Nieprawidlowa nazwa sieci lub haslo WPA (8-63 bajtow)");
    } else if (configuring || viewers.load() > 0) {
      sendError(requestId, "Kamera jest zajeta. Zatrzymaj nagrywanie");
    } else {
      pendingSsid = ssid->valuestring;
      pendingPassword = password->valuestring;
      configId = requestId;
      configState = "connecting";
      configError = "";
      configuring = true;
      configStarted = millis();
      if (mdnsStarted) { MDNS.end(); mdnsStarted = false; }
      wasConnected = false;
      WiFi.disconnect();
      WiFi.begin(pendingSsid.c_str(), pendingPassword.c_str());
      sendReply(reply("accepted", requestId));
    }
  } else {
    sendError(requestId, "Nieznana komenda");
  }
  cJSON_Delete(json);
}

static void pollSerial() {
  // Bounded work keeps camera and reconnect tasks responsive to malformed input.
  for (int i = 0; i < 256 && Serial.available(); i++) {
    const char value = Serial.read();
    if (value == '\n') {
      if (!discardLine && serialLength > 0) {
        serialLine[serialLength] = '\0';
        handleCommand(serialLine);
      }
      memset(serialLine, 0, sizeof(serialLine));
      serialLength = 0;
      discardLine = false;
    } else if (value != '\r') {
      if (serialLength < sizeof(serialLine) - 1 && !discardLine) serialLine[serialLength++] = value;
      else discardLine = true;
    }
  }
}

void setup() {
  Serial.begin(115200);
  Serial.setDebugOutput(false);
  const uint64_t mac = ESP.getEfuseMac();
  char id[17];
  snprintf(id, sizeof(id), "%04x%08x", static_cast<unsigned>(mac >> 32), static_cast<unsigned>(mac));
  deviceId = id;
  hostname = "espcam-" + deviceId.substring(deviceId.length() - 6);
  WiFi.persistent(false);
  WiFi.mode(WIFI_STA);
  WiFi.setHostname(hostname.c_str());
  WiFi.setSleep(false);
  WiFi.setAutoReconnect(true);
  settings.begin("espcam", false);
  const String stored = settings.getString("wifi", "");
  cJSON *json = cJSON_Parse(stored.c_str());
  cJSON *ssid = cJSON_GetObjectItemCaseSensitive(json, "ssid");
  cJSON *password = cJSON_GetObjectItemCaseSensitive(json, "password");
  if (cJSON_IsString(ssid) && cJSON_IsString(password) &&
      validCredentials(ssid->valuestring, password->valuestring, strlen(password->valuestring) == 0)) {
    savedSsid = ssid->valuestring;
    savedPassword = password->valuestring;
  }
  cJSON_Delete(json);
  initCamera();
  startServers();
  if (!savedSsid.isEmpty()) WiFi.begin(savedSsid.c_str(), savedPassword.c_str());
  cJSON *ready = reply("ready", "boot");
  addStatus(ready);
  sendReply(ready);
}

void loop() {
  pollSerial();
  const bool connected = WiFi.status() == WL_CONNECTED;
  if (configuring) {
    if (connected && WiFi.SSID() == pendingSsid && millis() - configStarted > 1000) {
      // Commit only working credentials; a failed attempt leaves the last good network intact.
      if (saveCredentials()) {
        savedSsid = pendingSsid;
        savedPassword = pendingPassword;
        configState = "connected";
      } else {
        configState = "failed";
        configError = "Polaczono z Wi-Fi, ale nie mozna zapisac ustawien w pamieci plytki";
      }
      pendingPassword = "";
      configuring = false;
    } else if (millis() - configStarted >= 30000) {
      configuring = false;
      configState = "failed";
      configError = "Nie polaczono z Wi-Fi. Sprawdz haslo, zasieg i pasmo 2.4 GHz";
      pendingPassword = "";
      WiFi.disconnect();
      if (!savedSsid.isEmpty()) WiFi.begin(savedSsid.c_str(), savedPassword.c_str());
    }
  }
  if (connected && !configuring && !wasConnected) {
    mdnsStarted = MDNS.begin(hostname.c_str());
    if (mdnsStarted) {
      MDNS.addService("espcam", "tcp", 80);
      MDNS.addServiceTxt("espcam", "tcp", "id", deviceId);
      MDNS.addServiceTxt("espcam", "tcp", "v", "1");
    }
  } else if (!connected && wasConnected && mdnsStarted) {
    MDNS.end();
    mdnsStarted = false;
  }
  wasConnected = connected && !configuring;
  delay(5);
}
