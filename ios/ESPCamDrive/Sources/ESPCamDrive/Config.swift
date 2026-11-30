import Foundation

enum Config {
    /// Wklej tutaj Client ID z Google Cloud Console (typ klienta: iOS).
    static let googleClientID = "178842329737-d38ott2g565p38qcna7srvds4g3859nu.apps.googleusercontent.com"

    static let scope = "https://www.googleapis.com/auth/drive.file"

    /// Schemat przekierowania Google dla klientów iOS = odwrócony Client ID.
    static var redirectScheme: String {
        googleClientID.split(separator: ".").reversed().joined(separator: ".")
    }
    static var redirectURI: String { "\(redirectScheme):/oauth2redirect" }
}

struct AppError: LocalizedError {
    let message: String
    init(_ message: String) { self.message = message }
    var errorDescription: String? { message }
}

extension Error {
    /// Czytelny, polski opis błędu (odpowiednik `Throwable.pl` z Androida).
    var pl: String {
        if let e = self as? URLError {
            switch e.code {
            case .timedOut: return "Przekroczono limit czasu"
            case .cannotFindHost, .dnsLookupFailed: return "Nie można znaleźć serwera"
            default: break
            }
        }
        return localizedDescription
    }
}
