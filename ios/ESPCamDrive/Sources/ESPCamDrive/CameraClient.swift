import Foundation
import AVFoundation
import CoreLocation
import UIKit

/// Połączenia do kamery idą przez WiFi, nawet gdy sieć WiFi kamery nie ma internetu.
private func localSession(timeout: TimeInterval) -> URLSessionConfiguration {
    let c = URLSessionConfiguration.ephemeral
    c.allowsCellularAccess = false
    c.timeoutIntervalForRequest = timeout
    c.requestCachePolicy = .reloadIgnoringLocalCacheData
    c.urlCache = nil
    return c
}

/// Zakłada standardowy szkic Arduino "CameraWebServer":
///   zdjęcie:  http://IP/capture   (port 80)
///   strumień: http://IP:81/stream (MJPEG)
struct CameraClient {
    let host: String

    private var base: String {
        var h = host.trimmingCharacters(in: .whitespacesAndNewlines)
        for p in ["http://", "https://"] where h.hasPrefix(p) { h.removeFirst(p.count) }
        while h.hasSuffix("/") { h.removeLast() }
        return h
    }
    private var hostOnly: String { String(base.split(separator: ":").first ?? "") }

    var captureURL: URL? { URL(string: "http://\(base)/capture") }
    var streamURL: URL? { URL(string: "http://\(hostOnly):81/stream") }

    func captureJPEG(timeout: TimeInterval = 10) async throws -> Data {
        guard let url = captureURL else { throw AppError("Nieprawidłowy adres kamery") }
        let session = URLSession(configuration: localSession(timeout: timeout))
        defer { session.finishTasksAndInvalidate() }
        let (data, resp) = try await session.data(from: url)
        guard (resp as? HTTPURLResponse)?.statusCode == 200,
              data.count > 1000, data[0] == 0xFF, data[1] == 0xD8
        else { throw AppError("Kamera nie zwróciła zdjęcia (sprawdź adres IP)") }
        return data
    }

    func livePreview(onFrame: @MainActor (UIImage) -> Void) async throws {
        guard let url = streamURL else { throw AppError("Nieprawidłowy adres kamery") }
        var parser = JpegFrames()
        var lastFrame = ContinuousClock.now
        var lastPreview = lastFrame - .seconds(1)

        for try await chunk in CameraStream.open(url) {
            try Task.checkCancellation()
            let now = ContinuousClock.now
            if let jpeg = parser.accept(chunk).last {
                lastFrame = now
                if now - lastPreview >= .milliseconds(40), let image = UIImage(data: jpeg) {
                    let preview = image.preparingThumbnail(of: CGSize(width: 800, height: 800)) ?? image
                    await onFrame(preview)
                    lastPreview = now
                }
            }
            if now - lastFrame > .seconds(10) {
                throw CameraDisconnected("Brak poprawnych klatek przez 10 s")
            }
        }
    }
}

/// Bezpieczna dla wątków flaga "zakończ nagrywanie".
final class StopFlag: @unchecked Sendable {
    private let lock = NSLock()
    private var value = false
    var isSet: Bool { lock.withLock { value } }
    func set() { lock.withLock { value = true } }
}

/// Tylko awarie połączenia z kamerą są ponawiane; błędy kodera i zapisu zatrzymują nagrywanie.
struct CameraDisconnected: LocalizedError {
    let reason: String
    init(_ reason: String) { self.reason = reason }
    var errorDescription: String? { "Utracono połączenie z kamerą: \(reason)" }
}

/// Strumień surowych danych z kamery. Kończy się błędem `CameraDisconnected`.
private enum CameraStream {
    static func open(_ url: URL) -> AsyncThrowingStream<Data, Error> {
        AsyncThrowingStream { continuation in
            let delegate = Delegate(continuation)
            // Brak danych przez 5 s przerywa połączenie.
            let session = URLSession(configuration: localSession(timeout: 5), delegate: delegate, delegateQueue: nil)
            let task = session.dataTask(with: url)
            continuation.onTermination = { _ in
                task.cancel()
                session.invalidateAndCancel()
            }
            task.resume()
        }
    }

    private final class Delegate: NSObject, URLSessionDataDelegate {
        let continuation: AsyncThrowingStream<Data, Error>.Continuation
        init(_ continuation: AsyncThrowingStream<Data, Error>.Continuation) { self.continuation = continuation }

        func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive response: URLResponse,
                        completionHandler: @escaping (URLSession.ResponseDisposition) -> Void) {
            let code = (response as? HTTPURLResponse)?.statusCode ?? 0
            if code == 200 {
                completionHandler(.allow)
            } else {
                continuation.finish(throwing: CameraDisconnected("Kamera HTTP \(code)"))
                completionHandler(.cancel)
            }
        }

        func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
            continuation.yield(data)
        }

        func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
            if let error, (error as? URLError)?.code != .cancelled {
                continuation.finish(throwing: CameraDisconnected(error.pl))
            } else {
                continuation.finish(throwing: CameraDisconnected("Koniec strumienia"))
            }
        }
    }
}

/// Jedno połączenie MJPEG zasila podgląd i niezależnie zamykane fragmenty MP4.
enum MJPEGRecorder {
    /// Wolne miejsce, poniżej którego nie zaczynamy nowego fragmentu.
    static let minFreeBytes: Int64 = 100 * 1024 * 1024

    static func record(
        camera: CameraClient,
        stop: StopFlag,
        recordingLocation: CLLocation? = nil,
        newFile: @MainActor () -> URL,
        onPreview: @MainActor (UIImage, Double) -> Void,
        onSegment: @MainActor (URL) -> Void
    ) async throws {
        guard let streamURL = camera.streamURL else { throw AppError("Nieprawidłowy adres kamery") }

        var segment: Mp4Segment?
        var segmentStart = ContinuousClock.now
        var spaceCheckedAt = segmentStart
        var lastPreview = ContinuousClock.now - .seconds(1)
        var sampleStart = ContinuousClock.now
        var sampleFrames = 0
        var fps = 0.0
        var parser = JpegFrames()

        func finishSegment() async throws {
            guard let current = segment else { return }
            segment = nil
            guard let file = try await current.finish() else { return }
            await onSegment(file)
        }

        do {
            var lastFrame = ContinuousClock.now
            streaming: for try await chunk in CameraStream.open(streamURL) {
                for jpeg in parser.accept(chunk) {
                    if stop.isSet { break streaming }
                    guard let image = UIImage(data: jpeg), let cg = image.cgImage else { continue }
                    let now = ContinuousClock.now
                    lastFrame = now

                    if segment == nil {
                        let file = await newFile()
                        // Zostawiamy miejsce na finalizację i inne aplikacje; nie zapełniamy dysku do końca.
                        if freeSpace(at: file.deletingLastPathComponent()) < minFreeBytes {
                            throw AppError("Za mało miejsca na nagranie (wymagane 100 MB)")
                        }
                        segment = try Mp4Segment(target: file, width: cg.width, height: cg.height,
                                                 location: recordingLocation)
                        segmentStart = now
                        spaceCheckedAt = now
                    } else if now - spaceCheckedAt >= .seconds(5), let target = segment?.target {
                        spaceCheckedAt = now
                        if freeSpace(at: target.deletingLastPathComponent()) < minFreeBytes {
                            try await finishSegment()
                            throw AppError("Za mało miejsca na dalsze nagrywanie (wymagane 100 MB)")
                        }
                    }
                    try segment?.addFrame(cg, at: now - segmentStart)

                    sampleFrames += 1
                    if now - sampleStart >= .seconds(1) {
                        fps = Double(sampleFrames) / seconds(now - sampleStart)
                        sampleStart = now
                        sampleFrames = 0
                    }
                    // Podgląd do 25 FPS; koder dostaje każdą zdekodowaną klatkę.
                    if now - lastPreview >= .milliseconds(40) {
                        let preview = image.preparingThumbnail(of: CGSize(width: 800, height: 800)) ?? image
                        await onPreview(preview, fps)
                        lastPreview = now
                    }
                }
                if stop.isSet { break }
                if ContinuousClock.now - lastFrame > .seconds(10) {
                    throw CameraDisconnected("Brak poprawnych klatek przez 10 s")
                }
            }
            try await finishSegment()
        } catch let error as CameraDisconnected {
            // Odebrane już klatki finalizujemy przed ponowieniem połączenia.
            try await finishSegment()
            if !stop.isSet { throw error }
        } catch {
            segment?.abort()
            throw error
        }
    }

    private static func seconds(_ d: Duration) -> Double {
        Double(d.components.seconds) + Double(d.components.attoseconds) / 1e18
    }

    private static func freeSpace(at directory: URL) -> Int64 {
        let values = try? directory.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey])
        return values?.volumeAvailableCapacityForImportantUsage ?? .max
    }
}

/// Jeden fragment filmu: koder H.264 zapisujący do ukrytego pliku roboczego,
/// który po zakończeniu zmienia nazwę na docelową. Klatki dostają znaczniki czasu rzeczywistego.
final class Mp4Segment {
    fileprivate let target: URL
    private let partial: URL
    private let writer: AVAssetWriter
    private let input: AVAssetWriterInput
    private let adaptor: AVAssetWriterInputPixelBufferAdaptor
    private let width: Int
    private let height: Int
    private var lastTime = -1.0
    private var written = 0

    init(target: URL, width srcW: Int, height srcH: Int, location: CLLocation?) throws {
        self.target = target
        partial = partialURL(for: target)
        width = srcW & ~1
        height = srcH & ~1
        try? FileManager.default.removeItem(at: partial)
        writer = try AVAssetWriter(outputURL: partial, fileType: .mp4)
        input = AVAssetWriterInput(mediaType: .video, outputSettings: [
            AVVideoCodecKey: AVVideoCodecType.h264,
            AVVideoWidthKey: width,
            AVVideoHeightKey: height,
            AVVideoCompressionPropertiesKey: [
                AVVideoAverageBitRateKey: min(max(width * height * 4, 1_000_000), 8_000_000),
                AVVideoExpectedSourceFrameRateKey: 20,
                AVVideoMaxKeyFrameIntervalDurationKey: 1,
            ],
        ])
        input.expectsMediaDataInRealTime = true
        adaptor = AVAssetWriterInputPixelBufferAdaptor(
            assetWriterInput: input,
            sourcePixelBufferAttributes: [
                kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA,
                kCVPixelBufferWidthKey as String: width,
                kCVPixelBufferHeightKey as String: height,
            ])
        // Pozycja z chwili naciśnięcia „Nagrywaj”; każdy fragment sesji dostaje tę samą.
        if let location {
            let item = AVMutableMetadataItem()
            item.identifier = .quickTimeUserDataLocationISO6709
            item.value = PhotoMetadata.iso6709(location) as NSString
            writer.metadata = [item]
        }
        guard writer.canAdd(input) else { throw AppError("Nie udało się zapisać filmu") }
        writer.add(input)
        guard writer.startWriting() else {
            throw AppError("Nie udało się zapisać filmu: \(writer.error?.localizedDescription ?? "koder")")
        }
        writer.startSession(atSourceTime: .zero)
    }

    /// Klatki, których koder nie nadąża przyjąć, są pomijane. Błąd kodera zatrzymuje nagrywanie.
    func addFrame(_ image: CGImage, at elapsed: Duration) throws {
        if writer.status == .failed {
            throw AppError("Nie udało się zapisać filmu: \(writer.error?.localizedDescription ?? "koder")")
        }
        let t = Double(elapsed.components.seconds) + Double(elapsed.components.attoseconds) / 1e18
        guard t > lastTime, input.isReadyForMoreMediaData,
              let pool = adaptor.pixelBufferPool,
              let buffer = Self.makeBuffer(image, pool: pool) else { return }
        if adaptor.append(buffer, withPresentationTime: CMTime(seconds: t, preferredTimescale: 1000)) {
            lastTime = t
            written += 1
        }
    }

    /// Zamyka plik i zwraca jego docelowy adres; nil, gdy nic nie zapisano.
    func finish() async throws -> URL? {
        guard written > 0 else {
            abort()
            return nil
        }
        input.markAsFinished()
        await writer.finishWriting()
        guard writer.status == .completed else {
            abort()
            throw AppError("Nie udało się zapisać filmu")
        }
        do {
            try? FileManager.default.removeItem(at: target)
            try FileManager.default.moveItem(at: partial, to: target)
        } catch {
            abort()
            throw AppError("Nie udało się zakończyć zapisu filmu")
        }
        return target
    }

    func abort() {
        if writer.status == .writing { writer.cancelWriting() }
        try? FileManager.default.removeItem(at: partial)
    }

    private static func makeBuffer(_ cg: CGImage, pool: CVPixelBufferPool) -> CVPixelBuffer? {
        var pb: CVPixelBuffer?
        CVPixelBufferPoolCreatePixelBuffer(nil, pool, &pb)
        guard let pb else { return nil }
        CVPixelBufferLockBaseAddress(pb, [])
        defer { CVPixelBufferUnlockBaseAddress(pb, []) }
        guard let ctx = CGContext(
            data: CVPixelBufferGetBaseAddress(pb),
            width: CVPixelBufferGetWidth(pb),
            height: CVPixelBufferGetHeight(pb),
            bitsPerComponent: 8,
            bytesPerRow: CVPixelBufferGetBytesPerRow(pb),
            space: CGColorSpaceCreateDeviceRGB(),
            bitmapInfo: CGImageAlphaInfo.noneSkipFirst.rawValue | CGBitmapInfo.byteOrder32Little.rawValue
        ) else { return nil }
        ctx.draw(cg, in: CGRect(x: 0, y: 0, width: CVPixelBufferGetWidth(pb), height: CVPixelBufferGetHeight(pb)))
        return pb
    }
}
