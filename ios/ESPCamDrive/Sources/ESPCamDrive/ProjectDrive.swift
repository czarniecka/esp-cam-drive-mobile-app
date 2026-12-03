import Foundation
import Security

struct ProjectDriveSettings: Codable {
    let endpoint: URL
    let key: String
    let revision: UUID

    static var saved: Self? { ProjectDriveStore.load("settings") }

    init(endpoint: String, key: String) throws {
        guard let url = URL(string: endpoint.trimmingCharacters(in: .whitespacesAndNewlines)),
              url.scheme == "https", url.host == "script.google.com",
              url.path.hasSuffix("/exec"), url.port == nil,
              url.user == nil, url.password == nil, url.query == nil, url.fragment == nil else {
            throw AppError("Podaj adres HTTPS wdrożenia Apps Script kończący się na /exec.")
        }
        let key = key.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !key.isEmpty else { throw AppError("Wpisz swój klucz wysyłki.") }
        self.endpoint = url
        self.key = key
        if let saved = Self.saved, saved.endpoint == url, saved.key == key {
            revision = saved.revision
        } else {
            revision = UUID()
        }
    }

    func save() throws { try ProjectDriveStore.save(self, account: "settings") }

    static func remove() throws { try ProjectDriveStore.remove("settings") }
}

private enum ProjectDriveStore {
    private static func query(_ account: String) -> [String: Any] {
        [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: "com.ola.espcamdrive.project-drive",
            kSecAttrAccount as String: account
        ]
    }

    static func load<Value: Decodable>(_ account: String) -> Value? {
        var attributes = query(account)
        attributes[kSecReturnData as String] = true
        attributes[kSecMatchLimit as String] = kSecMatchLimitOne
        var result: CFTypeRef?
        guard SecItemCopyMatching(attributes as CFDictionary, &result) == errSecSuccess,
              let data = result as? Data else { return nil }
        return try? JSONDecoder().decode(Value.self, from: data)
    }

    static func save<Value: Encodable>(_ value: Value, account: String) throws {
        let data = try JSONEncoder().encode(value)
        let lookup = query(account)
        let changes = [kSecValueData as String: data]
        var status = SecItemUpdate(lookup as CFDictionary, changes as CFDictionary)
        if status == errSecItemNotFound {
            var attributes = lookup
            attributes[kSecValueData as String] = data
            attributes[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
            status = SecItemAdd(attributes as CFDictionary, nil)
        }
        guard status == errSecSuccess else { throw AppError("Błąd zapisu w pęku kluczy iOS.") }
    }

    static func remove(_ account: String) throws {
        let status = SecItemDelete(query(account) as CFDictionary)
        guard status == errSecSuccess || status == errSecItemNotFound else {
            throw AppError("Błąd usuwania z pęku kluczy iOS.")
        }
    }
}

final class ProjectDrive: NSObject, URLSessionTaskDelegate {
    private struct StartRequest: Encodable {
        let key: String
        let name: String
        let size: Int64
    }

    private struct StartResponse: Decodable {
        let uploadUrl: URL?
        let error: String?
    }

    private struct Receipt: Decodable {
        let id: String
        let size: String
    }

    private lazy var session: URLSession = {
        let config = URLSessionConfiguration.ephemeral
        config.allowsCellularAccess = false
        config.timeoutIntervalForRequest = 30
        return URLSession(configuration: config, delegate: self, delegateQueue: nil)
    }()

    func upload(_ file: URL, settings: ProjectDriveSettings) async throws {
        guard let length = try file.resourceValues(forKeys: [.fileSizeKey]).fileSize, length > 0 else {
            throw AppError("Film jest pusty.")
        }
        let size = Int64(length)
        let account = account(for: file, settings: settings)
        var destination: URL
        if let saved: URL = ProjectDriveStore.load(account), validDriveURL(saved) {
            var probe = URLRequest(url: saved)
            probe.httpMethod = "PUT"
            probe.setValue("bytes */\(size)", forHTTPHeaderField: "Content-Range")
            let (body, response) = try await session.data(for: probe)
            let http = try httpResponse(response)
            switch http.statusCode {
            case 200, 201:
                try validateReceipt(body, size: size)
                return
            case 308 where http.value(forHTTPHeaderField: "Range") == nil:
                destination = saved
            case 308, 404, 410:
                // Gdy plik jest częściowy lub sesja wygasła, ponów przesłanie całego MP4.
                destination = try await start(file, size: size, settings: settings)
            default:
                throw AppError("Sprawdzenie sesji Dysku Google zwróciło HTTP \(http.statusCode).")
            }
        } else {
            destination = try await start(file, size: size, settings: settings)
        }
        try ProjectDriveStore.save(destination, account: account)

        var request = URLRequest(url: destination)
        request.httpMethod = "PUT"
        request.setValue("video/mp4", forHTTPHeaderField: "Content-Type")
        request.setValue("bytes 0-\(size - 1)/\(size)", forHTTPHeaderField: "Content-Range")
        let (body, response) = try await session.upload(for: request, fromFile: file)
        let http = try httpResponse(response)
        guard http.statusCode == 200 || http.statusCode == 201 else {
            throw AppError("Dysk Google zwrócił HTTP \(http.statusCode).")
        }
        try validateReceipt(body, size: size)
    }

    func clearSession(_ file: URL, settings: ProjectDriveSettings) {
        try? ProjectDriveStore.remove(account(for: file, settings: settings))
    }

    private func account(for file: URL, settings: ProjectDriveSettings) -> String {
        "\(settings.revision.uuidString):\(file.lastPathComponent)"
    }

    func urlSession(_ session: URLSession, task: URLSessionTask,
                    willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest,
                    completionHandler: @escaping (URLRequest?) -> Void) {
        // Przekierowanie odpowiedzi Apps Script obsługujemy jawnie w start().
        completionHandler(nil)
    }

    private func start(_ file: URL, size: Int64, settings: ProjectDriveSettings) async throws -> URL {
        var request = URLRequest(url: settings.endpoint)
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        request.httpBody = try JSONEncoder().encode(
            StartRequest(key: settings.key, name: file.lastPathComponent, size: size))
        let (body, response) = try await session.data(for: request)
        let initial = try httpResponse(response)
        let responseData: Data
        if [301, 302, 303, 307, 308].contains(initial.statusCode) {
            guard let location = initial.value(forHTTPHeaderField: "Location"),
                  let target = URL(string: location),
                  target.scheme == "https", target.host == "script.googleusercontent.com",
                  target.user == nil, target.password == nil, target.port == nil,
                  target.fragment == nil else {
                if let location = initial.value(forHTTPHeaderField: "Location"),
                   URL(string: location)?.host == "accounts.google.com" {
                    throw AppError("Apps Script przekierował do logowania. Sprawdź, czy wdrożenie jest dostępne bez logowania.")
                }
                throw AppError("Nieoczekiwane przekierowanie Apps Script (HTTP \(initial.statusCode)).")
            }
            // Adres zwraca jednorazową odpowiedź JSON. Żądanie GET nie zawiera klucza wysyłki.
            var read = URLRequest(url: target)
            read.httpMethod = "GET"
            read.setValue("application/json", forHTTPHeaderField: "Accept")
            let (data, response) = try await session.data(for: read)
            let result = try httpResponse(response)
            guard result.statusCode == 200 else {
                throw AppError("Odczyt odpowiedzi Apps Script zwrócił HTTP \(result.statusCode).")
            }
            responseData = data
        } else {
            guard initial.statusCode == 200 else {
                throw AppError("Apps Script zwrócił HTTP \(initial.statusCode).")
            }
            responseData = body
        }
        guard let result = try? JSONDecoder().decode(StartResponse.self, from: responseData) else {
            throw AppError("Apps Script zwrócił HTTP 200, ale odpowiedź nie zawiera poprawnego JSON sesji wysyłki.")
        }
        switch result.error {
        case "unauthorized": throw AppError("Backend odrzucił klucz wysyłki.")
        case "invalid_recording": throw AppError("Backend odrzucił nazwę lub rozmiar filmu.")
        case "project_not_configured": throw AppError("Backend nie ma skonfigurowanego folderu projektu.")
        case "missing_upload_session", "session_request_failed":
            throw AppError("Apps Script nie uzyskał sesji wysyłki od Dysku Google.")
        default: break
        }
        guard let url = result.uploadUrl, validDriveURL(url) else {
            throw AppError("Backend nie utworzył sesji wysyłki na Dysk Google.")
        }
        return url
    }

    private func validDriveURL(_ url: URL) -> Bool {
        url.scheme == "https" && url.host == "www.googleapis.com" && url.port == nil
            && url.user == nil && url.password == nil && url.fragment == nil
            && url.path == "/upload/drive/v3/files"
    }

    private func validateReceipt(_ data: Data, size: Int64) throws {
        guard let receipt = try? JSONDecoder().decode(Receipt.self, from: data),
              !receipt.id.isEmpty, Int64(receipt.size) == size else {
            throw AppError("Dysk Google nie potwierdził rozmiaru wysłanego filmu.")
        }
    }

    private func httpResponse(_ response: URLResponse) throws -> HTTPURLResponse {
        guard let http = response as? HTTPURLResponse else { throw AppError("Brak odpowiedzi HTTP.") }
        return http
    }
}
