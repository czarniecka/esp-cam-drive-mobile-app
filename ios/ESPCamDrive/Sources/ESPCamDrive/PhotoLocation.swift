import CoreLocation
import Foundation

/// Pozycja telefonu (ESP32 nie ma GPS) oraz utrzymywanie aplikacji przy życiu w tle.
/// Odbiór lokalizacji w tle nie pozwala systemowi zawiesić procesu, więc pętla zdjęć
/// i nagrywanie działają po zgaszeniu ekranu (odpowiednik KeepAliveService z Androida).
/// Uwaga: to rozwiązanie tylko do własnej instalacji, App Store by je odrzucił.
final class PhotoLocation: NSObject, ObservableObject, CLLocationManagerDelegate {
    /// Pozycje starsze niż 30 s nie trafiają do plików.
    static let maxAge: TimeInterval = 30

    private let lm = CLLocationManager()
    private var latest: CLLocation?
    private var geotag = false
    private var keepAlive = false
    private var visible = false
    private var updating = false
    /// Zmiana tej wartości odświeża widok także bez nowej pozycji (np. po zmianie ustawień systemu).
    @Published private var now = Date()

    /// Wywoływane po zmianie zgody na lokalizację.
    var onAuthorizationChange: (() -> Void)?

    override init() {
        super.init()
        lm.delegate = self
        lm.pausesLocationUpdatesAutomatically = false
        lm.allowsBackgroundLocationUpdates = true
        lm.showsBackgroundLocationIndicator = true
    }

    var hasPermission: Bool {
        lm.authorizationStatus == .authorizedWhenInUse || lm.authorizationStatus == .authorizedAlways
    }

    var isDenied: Bool {
        lm.authorizationStatus == .denied || lm.authorizationStatus == .restricted
    }

    var isUndetermined: Bool { lm.authorizationStatus == .notDetermined }

    func requestPermission() { lm.requestWhenInUseAuthorization() }

    var status: String {
        let checkedAt = now
        if !hasPermission { return "Brak zgody na lokalizację — zdjęcia bez GPS" }
        if !CLLocationManager.locationServicesEnabled() { return "Włącz lokalizację w telefonie — zdjęcia bez GPS" }
        guard let fresh = Self.fresh(latest, at: checkedAt) else {
            return "Czekam na świeżą pozycję telefonu — zdjęcia bez GPS"
        }
        return "Pozycja telefonu gotowa, dokładność ±\(Int(fresh.horizontalAccuracy)) m"
    }

    func tick() { now = Date() }

    /// Ustawia, czego potrzebujemy: pozycji do plików (`geotag`, tylko gdy ekran aplikacji jest widoczny
    /// albo działa cykl/nagrywanie) oraz podtrzymania w tle (`keepAlive`).
    func configure(geotag: Bool, keepAlive: Bool, visible: Bool) {
        self.geotag = geotag
        self.keepAlive = keepAlive
        self.visible = visible
        apply()
    }

    private func apply() {
        tick()
        let wanted = keepAlive || (geotag && visible)
        lm.desiredAccuracy = geotag ? kCLLocationAccuracyBest : kCLLocationAccuracyThreeKilometers
        lm.distanceFilter = geotag ? kCLDistanceFilterNone : 1000
        guard wanted else {
            if updating { lm.stopUpdatingLocation() }
            updating = false
            latest = nil
            return
        }
        if lm.authorizationStatus == .notDetermined { lm.requestWhenInUseAuthorization() }
        if hasPermission {
            lm.startUpdatingLocation()
            updating = true
            if latest == nil { latest = lm.location }
        }
    }

    func snapshot() -> CLLocation? {
        tick()
        guard hasPermission, CLLocationManager.locationServicesEnabled() else { return nil }
        return Self.fresh(latest, at: now)
    }

    static func fresh(_ location: CLLocation?, at date: Date) -> CLLocation? {
        guard let location else { return nil }
        let age = date.timeIntervalSince(location.timestamp)
        let c = location.coordinate
        guard age >= 0, age <= maxAge,
              location.horizontalAccuracy >= 0, location.horizontalAccuracy.isFinite,
              c.latitude.isFinite, c.longitude.isFinite,
              (-90.0...90.0).contains(c.latitude), (-180.0...180.0).contains(c.longitude)
        else { return nil }
        return location
    }

    // MARK: CLLocationManagerDelegate

    func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        apply()
        onAuthorizationChange?()
    }

    func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        for location in locations where latest == nil || location.timestamp >= latest!.timestamp {
            latest = location
        }
        tick()
    }

    func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {}
}
