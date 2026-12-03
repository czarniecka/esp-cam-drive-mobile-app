import QuickLook
import SwiftUI
import UIKit

/// Odświeża widok, gdy zmieni się stan logowania do Google.
private struct WithAuth<Content: View>: View {
    @ObservedObject var auth: GoogleAuth
    @ViewBuilder let content: (Bool) -> Content
    var body: some View { content(auth.isSignedIn) }
}

struct ContentView: View {
    @StateObject private var model = AppModel()
    @AppStorage("host") private var host = ""
    @AppStorage("cameraId") private var cameraId = ""
    @AppStorage("folder") private var folder = "ESP32-CAM"
    @AppStorage("autoMode") private var autoMode = false
    @AppStorage("intervalSec") private var interval = 1.0
    @AppStorage("projectAutoUpload") private var projectAutoUpload = false
    @AppStorage("recordingShortcut") private var recordingShortcut = ""
    @AppStorage("deleteAfter") private var deleteAfter = true
    @Environment(\.scenePhase) private var scenePhase
    @State private var showSettings = false
    @State private var preview: PreviewTarget?

    private var hostEmpty: Bool { host.trimmingCharacters(in: .whitespaces).isEmpty }

    var body: some View {
        NavigationStack {
            WithAuth(auth: model.auth) { signedIn in
                List {
                    if hostEmpty || (!signedIn && autoMode) { setupBanner(signedIn: signedIn) }
                    previewSection
                    controlsSection(signedIn: signedIn)
                    if autoMode && (model.autoRunning || model.autoStart != nil) { statsSection }
                    if !model.items.isEmpty { filesSection(signedIn: signedIn) }
                }
            }
            .navigationTitle("ESP Cam Drive")
            .toolbar {
                ToolbarItem(placement: .navigationBarTrailing) {
                    Button { showSettings = true } label: { Image(systemName: "gearshape") }
                }
            }
            .sheet(isPresented: $showSettings) {
                SettingsView(model: model, auth: model.auth)
            }
            .sheet(item: $preview) { target in
                QuickLookView(url: target.url).ignoresSafeArea()
            }
            .onAppear { if hostEmpty { showSettings = true } }
            .onChange(of: scenePhase) { model.setSceneActive($0 == .active) }
            .onChange(of: host) { model.setPreviewHost($0) }
            .onChange(of: projectAutoUpload) { _ in model.projectModeChanged() }
            .onOpenURL { url in
                guard !recordingShortcut.isEmpty,
                      url.absoluteString == "espcamdrive://toggle-recording/\(recordingShortcut)" else { return }
                model.toggleRecording(host: host)
            }
            .task { await findSavedCamera() }
        }
    }

    /// Po zmianie adresu IP kamera jest odnajdywana po stałym identyfikatorze (mDNS).
    private func findSavedCamera() async {
        let initialId = cameraId
        let initialHost = host
        guard !initialId.isEmpty || initialHost.trimmingCharacters(in: .whitespaces).isEmpty else { return }
        guard let cameras = try? await CameraDiscovery().find() else { return }
        let camera = initialId.isEmpty
            ? (cameras.count == 1 ? cameras.first : nil)
            : cameras.first { $0.deviceId == initialId }
        if let camera, !model.busy, !model.autoRunning, cameraId == initialId, host == initialHost {
            host = camera.host
            cameraId = camera.deviceId
        }
    }

    // MARK: Sekcje

    private func setupBanner(signedIn: Bool) -> some View {
        Section {
            VStack(alignment: .leading, spacing: 8) {
                Label("Najpierw skonfiguruj aplikację", systemImage: "exclamationmark.triangle.fill")
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(.orange)
                Text([hostEmpty ? "podaj adres IP kamery" : nil,
                      signedIn ? nil : "zaloguj się do Google"]
                        .compactMap { $0 }.joined(separator: ", ").capitalizedFirst)
                    .font(.footnote).foregroundStyle(.secondary)
                Button("Otwórz ustawienia") { showSettings = true }
                    .buttonStyle(.borderless)
            }
        }
    }

    private var statusColor: Color {
        if model.statusIsError { return .red }
        if model.autoRunning || model.recording { return .green }
        return .gray
    }

    private var previewSection: some View {
        Section {
            Toggle("Podgląd na żywo", isOn: Binding(
                get: { model.livePreview },
                set: { model.setLivePreview($0, host: host) }
            ))
            .disabled(hostEmpty)

            if model.livePreview {
                ZStack {
                    RoundedRectangle(cornerRadius: 12).fill(Color.secondary.opacity(0.12))
                    if let image = model.lastImage {
                        Image(uiImage: image)
                            .resizable().scaledToFit()
                            .clipShape(RoundedRectangle(cornerRadius: 12))
                    } else {
                        Image(systemName: "camera.viewfinder")
                            .font(.largeTitle)
                            .foregroundStyle(.secondary)
                            .accessibilityHidden(true)
                    }
                }
                .frame(height: 220)
                .listRowInsets(EdgeInsets(top: 8, leading: 8, bottom: 8, trailing: 8))
            }

            if !model.previewStatus.isEmpty {
                Text(model.previewStatus).font(.footnote).foregroundStyle(.secondary)
            }

            HStack(alignment: .top, spacing: 8) {
                Circle().fill(statusColor).frame(width: 10, height: 10).padding(.top, 4)
                Text(model.status).font(.footnote)
            }
            if model.recording {
                Label("REC \(formatDuration(Double(model.elapsed)))", systemImage: "circle.fill")
                    .font(.caption.weight(.bold)).monospacedDigit()
                    .foregroundStyle(.red)
                Text("\(model.connection) • \(String(format: "%.1f", model.fps)) FPS").font(.caption)
            }
            if model.geotagPhotos {
                Text(model.photoLocation.status).font(.caption)
            }
            if !model.photoLocationResult.isEmpty {
                Text("Ostatnie zdjęcie: \(model.photoLocationResult)").font(.caption)
            }
            if !model.videoLocationResult.isEmpty {
                Text("GPS filmu: \(model.videoLocationResult)").font(.caption)
            }
            if !model.sending.isEmpty {
                Text("Pliki w wysyłce: \(model.sending.count)").font(.caption)
            }
            if let error = model.uploadError {
                Text(error).font(.caption).foregroundStyle(.orange)
            }
        }
        .task(id: model.geotagPhotos) {
            while model.geotagPhotos && !Task.isCancelled {
                model.photoLocation.tick()
                try? await Task.sleep(nanoseconds: 1_000_000_000)
            }
        }
    }

    private func controlsSection(signedIn: Bool) -> some View {
        Section("Sterowanie") {
            Picker("Tryb", selection: $autoMode) {
                Text("Ręczny").tag(false)
                Text("Cykliczny").tag(true)
            }
            .pickerStyle(.segmented)
            .disabled(model.autoRunning || model.recording)

            Text(autoMode
                 ? "Zdjęcia robią się same w wybranym odstępie i od razu trafiają na Dysk."
                 : "Zdjęcie lub film pojawia się na liście, na Dysk wysyłasz je przyciskiem przy pliku.")
                .font(.footnote).foregroundStyle(.secondary)

            if projectAutoUpload && !model.projectQueue.isEmpty {
                Text("Filmy w kolejce na Wi-Fi: \(model.projectQueue.count)")
                    .font(.footnote).foregroundStyle(.secondary)
            }
            Text("Film zapisuje się na telefonie po zakończeniu nagrania. Po przerwie w połączeniu aplikacja zapisuje dotychczasowy obraz i próbuje połączyć się ponownie.")
                .font(.footnote).foregroundStyle(.secondary)

            if autoMode {
                Picker("Odstęp", selection: $interval) {
                    ForEach(intervalOptions, id: \.self) { Text(formatInterval($0)).tag($0) }
                }
                .pickerStyle(.menu)
                .disabled(model.autoRunning)

                if interval < 1 {
                    Text("Przy takim odstępie kamera i internet muszą wyrabiać ok. \(Int((1 / interval).rounded())) zdjęcia na sekundę. Jeśli nie zdążą, spóźnione klatki zostaną pominięte.")
                        .font(.footnote).foregroundStyle(.orange)
                }

                Toggle("Usuń z telefonu po wysłaniu", isOn: $deleteAfter)
                    .disabled(model.autoRunning)

                autoButton(signedIn: signedIn)
                    .listRowBackground(Color.clear)
            }

            manualButtons
                .listRowBackground(Color.clear)
        }
    }

    @ViewBuilder
    private func autoButton(signedIn: Bool) -> some View {
        if model.autoRunning {
            Button(role: .destructive) { model.stopAuto() } label: {
                Label("Zatrzymaj", systemImage: "stop.fill").frame(maxWidth: .infinity)
            }
            .buttonStyle(.borderedProminent).tint(.red).controlSize(.large)
        } else {
            Button {
                model.startAuto(host: host, interval: interval, folder: folder, deleteAfter: deleteAfter)
            } label: {
                Label("Start: zdjęcie co \(formatInterval(interval))", systemImage: "play.fill")
                    .frame(maxWidth: .infinity)
            }
            .buttonStyle(.borderedProminent).tint(.green).controlSize(.large)
            .disabled(hostEmpty || !signedIn || model.busy)
        }
    }

    private var manualButtons: some View {
        HStack(spacing: 12) {
            Button {
                Task { await model.photo(host: host, autoUpload: autoMode, folder: folder) }
            } label: {
                Label("Zdjęcie", systemImage: "camera.fill").frame(maxWidth: .infinity)
            }
            .disabled(model.busy || model.autoRunning || hostEmpty)

            if model.recording {
                Button(role: .destructive) { model.stopRecording() } label: {
                    Label("Zakończ", systemImage: "stop.circle.fill").frame(maxWidth: .infinity)
                }
            } else {
                Button {
                    model.toggleRecording(host: host)
                } label: {
                    Label("Nagrywaj", systemImage: "record.circle").frame(maxWidth: .infinity)
                }
                .disabled(model.busy || model.autoRunning || hostEmpty)
            }
        }
        .buttonStyle(.bordered)
        .controlSize(.large)
    }

    private var statsSection: some View {
        Section("Cykl") {
            HStack {
                StatTile(value: "\(model.captured)", label: "Zrobione")
                StatTile(value: "\(model.uploaded)", label: "Wysłane")
                StatTile(value: "\(model.pending)", label: "W kolejce")
                StatTile(value: "\(model.failed)", label: "Błędy",
                         tint: model.failed > 0 ? .red : .primary)
            }
            if let start = model.autoStart {
                LabeledContent("Czas działania") {
                    TimelineView(.periodic(from: .now, by: 1)) { ctx in
                        Text(formatDuration((model.autoEnd ?? ctx.date).timeIntervalSince(start)))
                            .monospacedDigit()
                    }
                }
            }
        }
    }

    private func filesSection(signedIn: Bool) -> some View {
        Section {
            ForEach(model.items) { item in
                ItemRow(item: item, sending: model.sending.contains(item.id),
                        queued: model.projectQueue.contains(item.id),
                        canUpload: item.isVideo ? model.projectSettings != nil : signedIn,
                        onOpen: { preview = PreviewTarget(url: item.url) },
                        onUpload: { model.sendItem(item.id, folder: folder) })
            }
        } header: {
            HStack {
                Text("Pliki (\(model.items.count))")
                Spacer()
                Button("Ponów wysyłki") { model.retryUploads() }
                    .textCase(nil)
                    .disabled(!signedIn && (model.projectSettings == nil || model.projectQueue.isEmpty))
            }
        }
    }
}

// MARK: Ustawienia

private struct SettingsView: View {
    @ObservedObject var model: AppModel
    @ObservedObject var auth: GoogleAuth
    @AppStorage("host") private var host = ""
    @AppStorage("cameraId") private var cameraId = ""
    @AppStorage("folder") private var folder = "ESP32-CAM"
    @Environment(\.dismiss) private var dismiss
    @AppStorage("projectAutoUpload") private var projectAutoUpload = false
    @AppStorage("recordingShortcut") private var recordingShortcut = ""
    @State private var searching = false
    @State private var cameras: [CameraConnection] = []
    @State private var discoveryStatus = ""
    @State private var projectEndpoint = ""
    @State private var projectKey = ""
    @State private var shortcutCopied = false

    private var setupEnabled: Bool { !model.busy && !model.autoRunning }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Button(searching ? "Wyszukiwanie…" : "Znajdź kamery w Wi-Fi") { Task { await search() } }
                        .disabled(!setupEnabled || searching)
                    ForEach(cameras, id: \.deviceId) { camera in
                        Button("\(camera.deviceId) · \(camera.host)") {
                            host = camera.host
                            cameraId = camera.deviceId
                            discoveryStatus = "Adres kamery zapisany"
                        }
                        .disabled(!setupEnabled)
                    }
                    if !discoveryStatus.isEmpty {
                        Text(discoveryStatus).font(.footnote)
                    }
                    TextField("Adres IP, np. 192.168.1.50", text: Binding(
                        get: { host },
                        set: { host = $0; cameraId = "" }))
                        .keyboardType(.numbersAndPunctuation)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .disabled(!setupEnabled)
                } header: {
                    Text("Kamera ESP32-CAM")
                } footer: {
                    Text("Telefon i kamera muszą mieć łączność w tej samej sieci WiFi. Wyszukiwanie wymaga firmware ESPCamDrive; ręczne IP działa także z CameraWebServer. Wi-Fi kamery ustaw raz z komputera lub z Androida (po USB); instrukcja: firmware/README.md.")
                }

                Section {
                    Toggle("Zapisuj GPS telefonu w zdjęciach i filmach", isOn: Binding(
                        get: { model.geotagPhotos },
                        set: { model.setGeotag($0) }))
                        .disabled(!setupEnabled)
                    if model.geotagPhotos { Text(model.photoLocation.status).font(.footnote) }
                    if !model.locationNotice.isEmpty {
                        Text(model.locationNotice).font(.footnote).foregroundStyle(.orange)
                    }
                } header: {
                    Text("Lokalizacja zdjęć i filmów")
                } footer: {
                    Text("Wybierz dokładną lokalizację. Telefon powinien być blisko kamery. Zdjęcia zapisują GPS w EXIF, a wszystkie fragmenty filmu — tę samą pozycję z chwili naciśnięcia Nagrywaj. Pozycja starsza niż 30 s jest pomijana; brak GPS nie blokuje zapisu. Współrzędne zostają również w pliku wysłanym na Dysk lub udostępnionym.")
                }

                Section {
                    TextField("Adres Apps Script (/exec)", text: $projectEndpoint)
                        .keyboardType(.URL)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                    SecureField(model.projectSettings == nil ? "Klucz wysyłki" : "Nowy klucz wysyłki", text: $projectKey)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                    Button("Zapisz ustawienia Dysku projektu") {
                        model.saveProjectSettings(endpoint: projectEndpoint, key: projectKey)
                        projectKey = ""
                    }
                    .disabled(projectEndpoint.isEmpty || projectKey.isEmpty || !model.sending.isEmpty)
                    if model.projectSettings != nil {
                        Button("Usuń konfigurację Dysku projektu", role: .destructive) {
                            model.removeProjectSettings()
                            projectEndpoint = ""
                        }
                        .disabled(!model.sending.isEmpty)
                    }
                    Picker("Wysyłka filmów", selection: $projectAutoUpload) {
                        Text("Ręcznie przez Wi-Fi").tag(false)
                        Text("Automatycznie przez Wi-Fi").tag(true)
                    }
                } header: {
                    Text("Dysk projektu")
                } footer: {
                    Text("Filmy pozostają na iPhonie. W trybie automatycznym aplikacja wysyła kolejkę, gdy jest otwarta i Wi-Fi ma dostęp do internetu.")
                }

                Section {
                    Button(shortcutCopied ? "Skopiowano adres skrótu" : "Kopiuj adres skrótu nagrywania") {
                        if recordingShortcut.isEmpty { recordingShortcut = UUID().uuidString.lowercased() }
                        UIPasteboard.general.setItems(
                            [["public.utf8-plain-text": "espcamdrive://toggle-recording/\(recordingShortcut)"]],
                            options: [.localOnly: true, .expirationDate: Date().addingTimeInterval(300)])
                        shortcutCopied = true
                    }
                    if !recordingShortcut.isEmpty {
                        Button("Wyłącz skrót", role: .destructive) {
                            recordingShortcut = ""
                            shortcutCopied = false
                        }
                    }
                } header: {
                    Text("Przycisk czynności")
                } footer: {
                    Text("W Skrótach dodaj akcję URL, wklej adres i dodaj akcję Otwórz adresy URL. Uruchom skrót ręcznie, a potem przypisz go w Ustawienia → Przycisk czynności → Skrót. Przytrzymaj przycisk, aby zacząć lub zakończyć film.")
                }

                Section {
                    GoogleRow(auth: auth) { Task { await model.signIn() } }
                    TextField("Folder na Dysku", text: $folder)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                } header: {
                    Text("Dysk Google dla zdjęć")
                } footer: {
                    Text("Aplikacja widzi tylko foldery i pliki, które sama utworzyła. Jeśli folder o tej nazwie nie istnieje, zostanie założony.")
                }

                if !model.status.isEmpty {
                    Section("Status") {
                        Text(model.status).font(.footnote)
                            .foregroundStyle(model.statusIsError ? .red : .secondary)
                    }
                }
            }
            .navigationTitle("Ustawienia")
            .onAppear { projectEndpoint = model.projectSettings?.endpoint.absoluteString ?? "" }
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Gotowe") { dismiss() }
                }
            }
        }
    }
}

extension SettingsView {
    fileprivate func search() async {
        searching = true
        discoveryStatus = "Szukam kamer w Wi-Fi…"
        do {
            cameras = try await CameraDiscovery().find()
            discoveryStatus = cameras.isEmpty
                ? "Nie znaleziono kamer. Sprawdź sieć Wi-Fi albo wpisz adres ręcznie."
                : "Wybierz kamerę"
        } catch {
            discoveryStatus = error.pl
        }
        searching = false
    }
}

// MARK: Elementy pomocnicze

private struct StatTile: View {
    let value: String
    let label: String
    var tint: Color = .primary

    var body: some View {
        VStack(spacing: 2) {
            Text(value).font(.title3.weight(.semibold)).monospacedDigit().foregroundStyle(tint)
            Text(label).font(.caption2).foregroundStyle(.secondary)
        }
        .frame(maxWidth: .infinity)
    }
}

private struct GoogleRow: View {
    @ObservedObject var auth: GoogleAuth
    let signIn: () -> Void

    var body: some View {
        if auth.isSignedIn {
            HStack {
                Label("Zalogowano", systemImage: "checkmark.circle.fill").foregroundStyle(.green)
                Spacer()
                Button("Wyloguj") { auth.signOut() }.buttonStyle(.borderless)
            }
        } else {
            Button(action: signIn) { Label("Zaloguj się do Google", systemImage: "person.crop.circle") }
        }
    }
}

private struct PreviewTarget: Identifiable {
    let url: URL
    var id: URL { url }
}

/// Podgląd pliku w systemowym przeglądarce (zdjęcie lub odtwarzacz filmu).
private struct QuickLookView: UIViewControllerRepresentable {
    let url: URL

    func makeCoordinator() -> Coordinator { Coordinator(url: url) }

    func makeUIViewController(context: Context) -> QLPreviewController {
        let controller = QLPreviewController()
        controller.dataSource = context.coordinator
        return controller
    }

    func updateUIViewController(_ controller: QLPreviewController, context: Context) {}

    final class Coordinator: NSObject, QLPreviewControllerDataSource {
        let url: URL
        init(url: URL) { self.url = url }
        func numberOfPreviewItems(in controller: QLPreviewController) -> Int { 1 }
        func previewController(_ controller: QLPreviewController, previewItemAt index: Int) -> QLPreviewItem {
            url as NSURL
        }
    }
}

private struct ItemRow: View {
    let item: Item
    let sending: Bool
    let queued: Bool
    let canUpload: Bool
    let onOpen: () -> Void
    let onUpload: () -> Void

    var body: some View {
        HStack(spacing: 12) {
            Button(action: onOpen) {
                HStack(spacing: 12) {
                    Group {
                        if let t = item.thumb {
                            Image(uiImage: t).resizable().scaledToFill()
                        } else {
                            Image(systemName: item.isVideo ? "video.fill" : "photo").foregroundStyle(.secondary)
                        }
                    }
                    .frame(width: 56, height: 56)
                    .background(Color.secondary.opacity(0.15))
                    .clipShape(RoundedRectangle(cornerRadius: 8))

                    VStack(alignment: .leading, spacing: 2) {
                        Text(item.url.lastPathComponent).font(.footnote)
                        Text(sending ? "Wysyłanie…" : queued ? "W kolejce" : "Otwórz")
                            .font(.caption2).foregroundStyle(.secondary)
                    }
                    Spacer(minLength: 0)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)

            ShareLink(item: item.url) { Image(systemName: "square.and.arrow.up") }
                .buttonStyle(.borderless)
            if item.uploaded {
                Image(systemName: "checkmark.icloud.fill").foregroundStyle(.green)
            } else {
                Button(action: onUpload) { Image(systemName: "icloud.and.arrow.up") }
                    .buttonStyle(.borderless)
                    .disabled(sending || !canUpload)
            }
        }
    }
}

private extension String {
    var capitalizedFirst: String { prefix(1).uppercased() + dropFirst() }
}
