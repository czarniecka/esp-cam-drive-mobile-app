import Combine
import CoreLocation
import Foundation
import Network
import UIKit

struct Item: Identifiable {
    /// Nazwa pliku: stała między uruchomieniami, więc status wysyłki można przywrócić po restarcie.
    var id: String { url.lastPathComponent }
    let url: URL
    let isVideo: Bool
    var uploaded = false
    var thumb: UIImage?
}

/// Cały stan aplikacji. Żyje tak długo jak proces, a pętle (cykl, nagrywanie) nie zależą od ekranu.
@MainActor
final class AppModel: ObservableObject {
    // Ogólne
    @Published var items: [Item] = []
    @Published var status = "Skonfiguruj kamerę (ikona ⚙︎)"
    @Published var statusIsError = false
    @Published var busy = false
    @Published var recording = false
    @Published var elapsed = 0
    @Published var fps = 0.0
    @Published var connection = "Gotowa"
    @Published var sending: Set<String> = []
    @Published var uploadError: String?
    @Published private(set) var projectSettings = ProjectDriveSettings.saved
    @Published private(set) var projectQueue: Set<String> = []
    @Published var lastImage: UIImage?
    @Published private(set) var livePreview = false
    @Published private(set) var previewStatus = ""

    // Tryb cykliczny
    @Published var autoRunning = false
    @Published var autoStart: Date?
    @Published var autoEnd: Date?
    @Published var captured = 0
    @Published var uploaded = 0
    @Published var failed = 0
    @Published var pending = 0

    // Lokalizacja zdjęć i filmów
    let photoLocation = PhotoLocation()
    @Published var geotagPhotos = UserDefaults.standard.bool(forKey: "geotagPhotos")
    @Published var photoLocationResult = ""
    @Published var videoLocationResult = ""
    @Published var locationNotice = ""

    let auth = GoogleAuth()
    private lazy var drive = DriveUploader(auth: auth)
    private let projectDrive = ProjectDrive()
    private let wifiMonitor = NWPathMonitor(requiredInterfaceType: .wifi)
    private var wifiAvailable = false
    private var projectRetry: Task<Void, Never>?
    private let library = UserDefaults.standard
    private var autoTask: Task<Void, Never>?
    private var previewTask: Task<Void, Never>?
    private var previewHost = ""
    private var stopFlag: StopFlag?
    private var cameraErrors = 0
    private var uploadErrorShown = false
    private var runningText = ""
    private var recordRetries = 0
    private var recordedSegments = 0
    private var sceneActive = true
    private var pendingGeotag = false
    private var bag = Set<AnyCancellable>()

    init() {
        photoLocation.objectWillChange
            .sink { [weak self] _ in self?.objectWillChange.send() }
            .store(in: &bag)
        photoLocation.onAuthorizationChange = { [weak self] in
            Task { @MainActor in self?.authorizationChanged() }
        }
        items = restoreItems()
        projectQueue = Set(items.filter {
            $0.isVideo && !$0.uploaded && library.bool(forKey: "project-pending:\($0.id)")
        }.map(\.id))
        wifiMonitor.pathUpdateHandler = { [weak self] path in
            let available = path.status == .satisfied
            Task { @MainActor in
                self?.wifiAvailable = available
                self?.scheduleProjectUploads()
            }
        }
        wifiMonitor.start(queue: DispatchQueue(label: "ESPCamDrive.WiFi"))
        refreshLocation()
    }

    private func setStatus(_ text: String, error: Bool = false) {
        status = text
        statusIsError = error
    }

    // MARK: Lokalizacja

    func setSceneActive(_ active: Bool) {
        sceneActive = active
        updateLivePreview()
        refreshLocation()
        scheduleProjectUploads()
    }

    private func refreshLocation() {
        photoLocation.configure(geotag: geotagPhotos, keepAlive: autoRunning || recording, visible: sceneActive)
    }

    /// Przełącznik w ustawieniach. Zgoda na lokalizację jest pytana przy pierwszym włączeniu.
    func setGeotag(_ enabled: Bool) {
        guard !busy, !autoRunning else { return }
        locationNotice = ""
        if enabled && !photoLocation.hasPermission {
            if photoLocation.isUndetermined {
                pendingGeotag = true
                photoLocation.requestPermission()
            } else {
                locationNotice = Self.deniedNotice
            }
            return
        }
        applyGeotag(enabled)
    }

    private static let deniedNotice =
        "Brak zgody na lokalizację. Zdjęcia i filmy będą bez GPS; zgodę możesz zmienić w Ustawieniach iOS."

    private func applyGeotag(_ enabled: Bool) {
        geotagPhotos = enabled && photoLocation.hasPermission
        library.set(geotagPhotos, forKey: "geotagPhotos")
        refreshLocation()
    }

    private func authorizationChanged() {
        guard pendingGeotag else { return }
        pendingGeotag = false
        if photoLocation.hasPermission { applyGeotag(true) } else { locationNotice = Self.deniedNotice }
    }

    // MARK: Google

    func signIn() async {
        do { try await auth.signIn(); setStatus("Zalogowano do Google") }
        catch { setStatus("Logowanie: \(error.pl)", error: true) }
    }

    // MARK: Zdjęcie / film (ręcznie)

    func setLivePreview(_ enabled: Bool, host: String) {
        livePreview = enabled
        setPreviewHost(host)
    }

    func setPreviewHost(_ host: String) {
        if previewHost != host {
            stopPreviewStream()
            lastImage = nil
            previewHost = host
        }
        updateLivePreview()
    }

    private func updateLivePreview() {
        guard livePreview, sceneActive,
              !previewHost.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              !busy, !autoRunning, !recording else {
            stopPreviewStream()
            previewStatus = autoRunning && livePreview ? "Podgląd wznawia się po zakończeniu cyklu zdjęć." : ""
            if !recording || !livePreview { lastImage = nil }
            return
        }
        guard previewTask == nil else { return }
        lastImage = nil
        previewStatus = "Łączę podgląd z kamerą…"
        let host = previewHost
        previewTask = Task { [weak self] in
            do {
                try await CameraClient(host: host).livePreview { image in
                    guard let self, !Task.isCancelled else { return }
                    if self.lastImage == nil { self.previewStatus = "" }
                    self.lastImage = image
                }
                guard !Task.isCancelled else { return }
                self?.previewStatus = "Podgląd zakończony"
            } catch {
                guard !Task.isCancelled else { return }
                self?.previewStatus = "Podgląd: \(error.pl)"
            }
            self?.previewTask = nil
            self?.livePreview = false
            self?.lastImage = nil
        }
    }

    private func stopPreviewStream() {
        previewTask?.cancel()
        previewTask = nil
    }

    func photo(host: String, autoUpload: Bool, folder: String) async {
        guard !busy, !autoRunning else { return }
        busy = true
        updateLivePreview()
        defer {
            busy = false
            updateLivePreview()
        }
        setStatus("Pobieram zdjęcie…")
        do {
            let location = geotagPhotos ? photoLocation.snapshot() : nil
            let data = try await CameraClient(host: host).captureJPEG()
            let url = Self.newFileURL(prefix: "IMG", ext: "jpg")
            photoLocationResult = try savePhoto(to: url, data: data, location: location)
            let image = UIImage(data: data)
            let item = Item(url: url, isVideo: false,
                            thumb: image?.preparingThumbnail(of: CGSize(width: 120, height: 120)))
            insert(item)
            setStatus("Zdjęcie zapisane. \(photoLocationResult)")
            if autoUpload { await uploadItem(item.id, folder: folder) }
        } catch {
            setStatus("Błąd: \(error.pl)", error: true)
        }
    }

    func toggleRecording(host: String) {
        if recording {
            stopRecording()
        } else if host.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            setStatus("Najpierw ustaw adres kamery.", error: true)
        } else {
            startRecording(host: host)
        }
    }

    private func startRecording(host: String) {
        guard !busy, !autoRunning, !recording else { return }
        // Pozycja jest pobierana raz, przed połączeniem, i zostaje dla wszystkich fragmentów.
        let location = geotagPhotos ? photoLocation.snapshot() : nil
        if let location {
            videoLocationResult = "pozycja z początku nagrywania (±\(Int(location.horizontalAccuracy)) m)"
        } else if geotagPhotos {
            videoLocationResult = "brak świeżej pozycji przy starcie — film bez GPS"
        } else {
            videoLocationResult = "wyłączony"
        }
        busy = true
        recording = true
        updateLivePreview()
        elapsed = 0
        fps = 0
        connection = "Łączenie…"
        recordRetries = 0
        recordedSegments = 0
        let flag = StopFlag()
        stopFlag = flag
        Task { await runRecording(host: host, flag: flag, location: location) }
    }

    private func runRecording(host: String,
                              flag: StopFlag, location: CLLocation?) async {
        let started = Date()
        let ticker = Task {
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 1_000_000_000)
                elapsed = Int(Date().timeIntervalSince(started))
            }
        }
        refreshLocation()   // lokalizacja w tle utrzymuje aplikację przy życiu po zgaszeniu ekranu
        if photoLocation.isDenied {
            setStatus("Włącz lokalizację dla aplikacji w Ustawieniach, inaczej nagrywanie zatrzyma się po zgaszeniu ekranu",
                      error: true)
        } else {
            setStatus("Łączę z kamerą…")
        }
        do {
            while !flag.isSet {
                do {
                    try await MJPEGRecorder.record(
                        camera: CameraClient(host: host), stop: flag,
                        recordingLocation: location,
                        newFile: { Self.newFileURL(prefix: "VID", ext: "mp4") },
                        onPreview: { [weak self] image, measuredFps in
                            self?.handlePreview(image, measuredFps, flag: flag)
                        },
                        onSegment: { [weak self] file in
                            self?.handleSegment(file)
                        })
                } catch is CameraDisconnected {
                    if flag.isSet { break }
                    recordRetries += 1
                    fps = 0
                    let wait = min(15, recordRetries * 2)
                    connection = "Ponawianie połączenia (\(recordRetries))"
                    setStatus("Brak obrazu. Ponowna próba za \(wait) s…", error: true)
                    // Stop sprawdzamy często także podczas oczekiwania na kolejną próbę.
                    for _ in 0..<(wait * 4) where !flag.isSet {
                        try? await Task.sleep(nanoseconds: 250_000_000)
                    }
                }
            }
            switch recordedSegments {
            case 0: setStatus("Zatrzymano - brak nagrania")
            case 1: setStatus("Film zapisany na telefonie")
            default: setStatus("Zapisano \(recordedSegments) pliki po przerwach w połączeniu")
            }
        } catch {
            setStatus("Nagrywanie zatrzymane: \(error.pl). Zapisane fragmenty pozostają na telefonie.", error: true)
        }
        ticker.cancel()
        recording = false
        stopFlag = nil
        busy = false
        fps = 0
        connection = "Gotowa"
        updateLivePreview()
        refreshLocation()
    }

    private func handlePreview(_ image: UIImage, _ measuredFps: Double, flag: StopFlag) {
        if livePreview && sceneActive { lastImage = image }
        fps = measuredFps
        if !flag.isSet && connection != "Połączono" {
            connection = "Połączono"
            setStatus("Nagrywam")
        }
        recordRetries = 0
    }

    private func handleSegment(_ file: URL) {
        recordedSegments += 1
        let item = Item(url: file, isVideo: true)
        insert(item)
        if library.bool(forKey: "projectAutoUpload") {
            library.set(true, forKey: "project-pending:\(item.id)")
            projectQueue.insert(item.id)
            scheduleProjectUploads()
        }
    }

    func stopRecording() {
        stopFlag?.set()
        setStatus("Kończę nagrywanie…")
    }

    // MARK: Dysk projektu (MP4)

    func saveProjectSettings(endpoint: String, key: String) {
        guard sending.isEmpty else { return }
        do {
            let settings = try ProjectDriveSettings(endpoint: endpoint, key: key)
            try settings.save()
            projectSettings = settings
            setStatus("Zapisano ustawienia Dysku projektu")
            scheduleProjectUploads()
        } catch {
            setStatus(error.pl, error: true)
        }
    }

    func removeProjectSettings() {
        guard sending.isEmpty else { return }
        do {
            try ProjectDriveSettings.remove()
            projectSettings = nil
        } catch {
            setStatus(error.pl, error: true)
        }
    }

    func projectModeChanged() {
        if !library.bool(forKey: "projectAutoUpload") { projectRetry?.cancel() }
        scheduleProjectUploads()
    }

    private func scheduleProjectUploads() {
        guard projectRetry == nil, sceneActive, wifiAvailable, projectSettings != nil,
              library.bool(forKey: "projectAutoUpload"), !projectQueue.isEmpty else { return }
        projectRetry = Task { [weak self] in
            guard let self else { return }
            await self.drainProjectQueue()
        }
    }

    private func drainProjectQueue() async {
        defer { projectRetry = nil }
        while !Task.isCancelled, sceneActive, wifiAvailable,
              library.bool(forKey: "projectAutoUpload"),
              let item = items.reversed().first(where: {
                  projectQueue.contains($0.id) && !sending.contains($0.id)
              }) {
            if !(await uploadProjectItem(item)) {
                do { try await Task.sleep(for: .seconds(45)) }
                catch { return }
            }
        }
    }

    private func uploadProjectItem(_ item: Item) async -> Bool {
        guard let settings = projectSettings else {
            setStatus("Ustaw adres i klucz Dysku projektu.", error: true)
            return false
        }
        guard wifiAvailable else {
            setStatus("Połącz się z Wi-Fi, aby wysłać film. Plik jest na telefonie.", error: true)
            return false
        }
        guard items.first(where: { $0.id == item.id })?.uploaded == false,
              !sending.contains(item.id) else { return true }
        sending.insert(item.id)
        defer { sending.remove(item.id) }
        do {
            try await projectDrive.upload(item.url, settings: settings)
            library.set(true, forKey: "sent:\(item.id)")
            library.removeObject(forKey: "project-pending:\(item.id)")
            library.removeObject(forKey: "pending:\(item.id)")
            projectQueue.remove(item.id)
            projectDrive.clearSession(item.url, settings: settings)
            if let index = items.firstIndex(where: { $0.id == item.id }) { items[index].uploaded = true }
            uploadError = nil
            if !recording && !autoRunning { setStatus("Wysłano na Dysk projektu: \(item.id)") }
            return true
        } catch {
            if Task.isCancelled { return false }
            uploadError = "Nie wysłano \(item.id): \(error.pl). Film jest na telefonie."
            return false
        }
    }

    private func insert(_ item: Item) {
        items.removeAll { $0.id == item.id }
        items.insert(item, at: 0)
    }

    // MARK: Wysyłka (ręczna)

    func sendItem(_ id: String, folder: String) {
        if let item = items.first(where: { $0.id == id }), item.isVideo {
            Task { _ = await uploadProjectItem(item); scheduleProjectUploads() }
            return
        }
        Task { await uploadItem(id, folder: folder) }
    }

    func uploadItem(_ id: String, folder: String) async {
        guard let item = items.first(where: { $0.id == id }) else { return }
        if item.uploaded || sending.contains(id) { return }
        sending.insert(id)
        defer { sending.remove(id) }
        // Docelowy folder zapisujemy przed próbą wysyłki, żeby dało się ją ponowić po restarcie.
        library.set(folder, forKey: "pending:\(item.id)")
        if !recording && !autoRunning { setStatus("Wysyłam \(item.id)…") }
        do {
            try await drive.upload(fileURL: item.url,
                                   mime: item.isVideo ? "video/mp4" : "image/jpeg",
                                   folderName: folder)
            library.set(true, forKey: "sent:\(item.id)")
            library.removeObject(forKey: "pending:\(item.id)")
            uploadError = nil
            if let j = items.firstIndex(where: { $0.id == id }) { items[j].uploaded = true }
            if !recording && !autoRunning { setStatus("Wysłano na Dysk: \(item.id)") }
        } catch {
            uploadError = "Nie wysłano \(item.id): \(error.pl). Plik jest na telefonie."
            if !recording && !autoRunning { setStatus("Błąd wysyłki: \(error.pl). Możesz ponowić wysyłkę.", error: true) }
        }
    }

    /// Ponawia zapisane, niezakończone zlecenia do ich poprzednich folderów, także po restarcie aplikacji.
    func retryUploads() {
        if projectSettings != nil {
            Task {
                for item in items.reversed() where projectQueue.contains(item.id) {
                    if !(await uploadProjectItem(item)) { break }
                }
                scheduleProjectUploads()
            }
        }
        guard auth.isSignedIn else { return }
        for item in items where !item.uploaded && !projectQueue.contains(item.id) {
            guard let folder = library.string(forKey: "pending:\(item.id)") else { continue }
            Task { await uploadItem(item.id, folder: folder) }
        }
    }

    // MARK: Tryb cykliczny

    /// Zdjęcia robione ze stałą częstotliwością. Wysyłka działa równolegle w tle,
    /// więc wolne łącze nie opóźnia kolejnych zdjęć.
    func startAuto(host: String, interval: Double, folder: String, deleteAfter: Bool) {
        guard autoTask == nil, !busy, !recording else { return }
        captured = 0; uploaded = 0; failed = 0; pending = 0
        cameraErrors = 0
        uploadErrorShown = false
        autoStart = Date()
        autoEnd = nil
        autoRunning = true
        updateLivePreview()
        runningText = "Cykl działa: zdjęcie co \(formatInterval(interval))"

        refreshLocation()   // lokalizacja w tle utrzymuje aplikację przy życiu po zgaszeniu ekranu
        if photoLocation.isDenied {
            setStatus("Włącz lokalizację dla aplikacji w Ustawieniach, inaczej cykl zatrzyma się po zgaszeniu ekranu", error: true)
        } else {
            setStatus(runningText)
        }

        let camera = CameraClient(host: host)
        autoTask = Task { [weak self] in
            let clock = ContinuousClock()
            let step = Duration.milliseconds(Int64((interval * 1000).rounded()))
            var next = clock.now
            while !Task.isCancelled {
                guard let self else { break }
                next = next.advanced(by: step)
                await self.autoShot(camera: camera, folder: folder, deleteAfter: deleteAfter)
                if clock.now > next { next = clock.now }   // spóźnione klatki pomijamy, nie nadganiamy
                try? await clock.sleep(until: next)
            }
        }
    }

    func stopAuto() {
        autoTask?.cancel()
        autoTask = nil
        autoRunning = false
        updateLivePreview()
        autoEnd = Date()
        refreshLocation()
        setStatus("Zatrzymano")
    }

    private func autoShot(camera: CameraClient, folder: String, deleteAfter: Bool) async {
        do {
            let location = geotagPhotos ? photoLocation.snapshot() : nil
            let data = try await camera.captureJPEG(timeout: 5)
            if Task.isCancelled || !autoRunning { return }
            let url = Self.newFileURL(prefix: "IMG", ext: "jpg")
            photoLocationResult = try savePhoto(to: url, data: data, location: location)
            captured += 1
            insert(Item(url: url, isVideo: false))
            library.set(folder, forKey: "pending:\(url.lastPathComponent)")
            if cameraErrors > 0 {
                cameraErrors = 0
                setStatus(runningText)
            }
            pending += 1
            Task { [weak self] in
                await self?.autoUpload(url: url, folder: folder, deleteAfter: deleteAfter)
            }
        } catch {
            if Task.isCancelled || !autoRunning { return }
            cameraErrors += 1
            failed += 1
            setStatus("Kamera nie odpowiada (\(cameraErrors) z rzędu): \(error.pl)", error: true)
        }
    }

    private func autoUpload(url: URL, folder: String, deleteAfter: Bool) async {
        let id = url.lastPathComponent
        if sending.contains(id) { pending -= 1; return }
        sending.insert(id)
        defer {
            sending.remove(id)
            pending -= 1
        }
        do {
            try await drive.upload(fileURL: url, mime: "image/jpeg", folderName: folder)
            uploaded += 1
            library.set(true, forKey: "sent:\(id)")
            library.removeObject(forKey: "pending:\(id)")
            if let j = items.firstIndex(where: { $0.id == id }) { items[j].uploaded = true }
            if deleteAfter {
                do {
                    try FileManager.default.removeItem(at: url)
                    items.removeAll { $0.id == id }
                    library.removeObject(forKey: "sent:\(id)")
                } catch {}
            }
            if uploadErrorShown && cameraErrors == 0 {
                uploadErrorShown = false
                if autoRunning { setStatus(runningText) }
            }
        } catch {
            // Plik zostaje na telefonie (Pliki → ESP Cam Drive → ESPCam).
            failed += 1
            uploadErrorShown = true
            setStatus("Błąd wysyłki: \(error.pl)", error: true)
        }
    }

    // MARK: Pliki

    private static let stampFormatter: DateFormatter = {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.dateFormat = "yyyyMMdd_HHmmss_SSS"   // z milisekundami: przy 0,5 s nazwy muszą być unikalne
        return f
    }()

    private static func mediaDirectory() -> URL {
        let dir = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("ESPCam", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }

    private static func newFileURL(prefix: String, ext: String) -> URL {
        let unique = UUID().uuidString.prefix(8).lowercased()
        return mediaDirectory()
            .appendingPathComponent("\(prefix)_\(stampFormatter.string(from: Date()))_\(unique).\(ext)")
    }

    /// Lista plików i status wysyłki są przywracane po restarcie. Pliki robocze są ukryte.
    private func restoreItems() -> [Item] {
        let keys: [URLResourceKey] = [.contentModificationDateKey, .fileSizeKey]
        let urls = (try? FileManager.default.contentsOfDirectory(
            at: Self.mediaDirectory(), includingPropertiesForKeys: keys, options: [.skipsHiddenFiles])) ?? []
        return urls
            .filter { ["jpg", "mp4"].contains($0.pathExtension) }
            .compactMap { url -> (URL, Date)? in
                let values = try? url.resourceValues(forKeys: Set(keys))
                guard (values?.fileSize ?? 0) > 0 else { return nil }
                return (url, values?.contentModificationDate ?? .distantPast)
            }
            .sorted { $0.1 > $1.1 }
            .map { url, _ in
                Item(url: url, isVideo: url.pathExtension == "mp4",
                     uploaded: library.bool(forKey: "sent:\(url.lastPathComponent)"))
            }
    }

    /// Zapis przez plik roboczy: błąd metadanych nie może zgubić zdjęcia ani opublikować uszkodzonego pliku.
    private func savePhoto(to url: URL, data: Data, location: CLLocation?) throws -> String {
        let partial = partialURL(for: url)
        defer { try? FileManager.default.removeItem(at: partial) }
        let result: String
        if let location {
            if let tagged = PhotoMetadata.writeLocation(data, location) {
                try tagged.write(to: partial)
                result = "GPS zapisany w EXIF (±\(Int(location.horizontalAccuracy)) m)"
            } else {
                try data.write(to: partial)
                result = "Nie udało się zapisać GPS — zdjęcie bez lokalizacji"
            }
        } else {
            try data.write(to: partial)
            result = geotagPhotos ? "Brak świeżej pozycji — zdjęcie bez GPS" : "GPS wyłączony"
        }
        do { try FileManager.default.moveItem(at: partial, to: url) }
        catch { throw AppError("Nie udało się zapisać zdjęcia") }
        return result
    }
}
