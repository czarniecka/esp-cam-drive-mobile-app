import QuickLook
import SwiftUI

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
    @AppStorage("uploadVideo") private var uploadVideo = false
    @AppStorage("deleteAfter") private var deleteAfter = true
    @Environment(\.scenePhase) private var scenePhase
    @State private var showSettings = false
    @State private var preview: PreviewTarget?

    private var hostEmpty: Bool { host.trimmingCharacters(in: .whitespaces).isEmpty }

    var body: some View {
        NavigationStack {
            WithAuth(auth: model.auth) { signedIn in
                List {
                    if hostEmpty || !signedIn { setupBanner(signedIn: signedIn) }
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
            ZStack {
                RoundedRectangle(cornerRadius: 12).fill(Color.secondary.opacity(0.12))
                if let img = model.lastImage {
                    Image(uiImage: img)
                        .resizable().scaledToFit()
                        .clipShape(RoundedRectangle(cornerRadius: 12))
                } else {
                    VStack(spacing: 8) {
                        Image(systemName: "camera.viewfinder").font(.largeTitle)
                        Text("Brak podglądu").font(.footnote)
                    }
                    .foregroundStyle(.secondary)
                }
            }
            .frame(height: 220)
            .overlay(alignment: .topLeading) {
                if model.recording {
                    Label("REC \(formatDuration(Double(model.elapsed)))", systemImage: "circle.fill")
                        .font(.caption.weight(.bold)).monospacedDigit()
                        .foregroundStyle(.white)
                        .padding(.horizontal, 8).padding(.vertical, 4)
                        .background(Color.red, in: Capsule())
                        .padding(8)
                }
            }
            .listRowInsets(EdgeInsets(top: 8, leading: 8, bottom: 8, trailing: 8))

            HStack(alignment: .top, spacing: 8) {
                Circle().fill(statusColor).frame(width: 10, height: 10).padding(.top, 4)
                Text(model.status).font(.footnote)
            }
            if model.recording {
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

            Toggle("Wysyłaj fragmenty filmu na Dysk", isOn: $uploadVideo)
                .disabled(model.autoRunning || model.recording || !signedIn)
            Text("Film zapisuje się co minutę. Podgląd działa również podczas nagrywania.")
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

            manualButtons(signedIn: signedIn)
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

    private func manualButtons(signedIn: Bool) -> some View {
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
                    model.startRecording(host: host, autoUpload: uploadVideo && signedIn, folder: folder)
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
                        onOpen: { preview = PreviewTarget(url: item.url) },
                        onUpload: { model.sendItem(item.id, folder: folder) })
            }
        } header: {
            HStack {
                Text("Pliki (\(model.items.count))")
                Spacer()
                Button("Ponów wysyłki") { model.retryUploads() }
                    .textCase(nil)
                    .disabled(!signedIn)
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
    @State private var searching = false
    @State private var cameras: [CameraConnection] = []
    @State private var discoveryStatus = ""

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
                    GoogleRow(auth: auth) { Task { await model.signIn() } }
                    TextField("Folder na Dysku", text: $folder)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                } header: {
                    Text("Dysk Google")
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
                        Text(sending ? "Wysyłanie…" : "Otwórz")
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
                    .disabled(sending)
            }
        }
    }
}

private extension String {
    var capitalizedFirst: String { prefix(1).uppercased() + dropFirst() }
}
