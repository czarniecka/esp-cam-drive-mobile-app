import Foundation
import Network

struct CameraConnection: Equatable {
    let host: String
    let deviceId: String
}

/// Firmware ogłasza _espcam._tcp ze stałym identyfikatorem, niezależnym od adresu DHCP.
final class CameraDiscovery {
    private static let deviceIdPattern = try! NSRegularExpression(pattern: "^[0-9a-f]{12}$")

    func find(timeout: TimeInterval = 7) async throws -> [CameraConnection] {
        let session = Session()
        return try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { continuation in
                session.start(timeout: timeout, continuation: continuation)
            }
        } onCancel: {
            session.finish()
        }
    }

    private final class Session: @unchecked Sendable {
        private let queue = DispatchQueue(label: "espcam.discovery")
        private var browser: NWBrowser?
        private var connections: [String: NWConnection] = [:]
        private var found: [String: CameraConnection] = [:]
        private var order: [String] = []
        private var continuation: CheckedContinuation<[CameraConnection], Error>?
        private var finished = false

        func start(timeout: TimeInterval, continuation: CheckedContinuation<[CameraConnection], Error>) {
            queue.async {
                guard !self.finished else { continuation.resume(returning: []); return }
                self.continuation = continuation
                let browser = NWBrowser(for: .bonjourWithTXTRecord(type: "_espcam._tcp", domain: nil), using: .tcp)
                self.browser = browser
                browser.stateUpdateHandler = { state in
                    if case .failed = state { self.fail(AppError("Nie można wyszukać kamer w Wi-Fi")) }
                }
                browser.browseResultsChangedHandler = { results, _ in
                    for result in results { self.resolve(result) }
                }
                browser.start(queue: self.queue)
                self.queue.asyncAfter(deadline: .now() + timeout) { self.complete() }
            }
        }

        func finish() { queue.async { self.complete() } }

        private func resolve(_ result: NWBrowser.Result) {
            guard case .service(let name, _, _, _) = result.endpoint,
                  case .bonjour(let txt) = result.metadata,
                  let id = txt["id"], connections[name] == nil,
                  CameraDiscovery.deviceIdPattern.firstMatch(in: id, range: NSRange(id.startIndex..., in: id)) != nil
            else { return }
            let parameters = NWParameters.tcp
            (parameters.defaultProtocolStack.internetProtocol as? NWProtocolIP.Options)?.version = .v4
            let connection = NWConnection(to: result.endpoint, using: parameters)
            connections[name] = connection
            connection.stateUpdateHandler = { [weak self, weak connection] state in
                guard let self, let connection else { return }
                switch state {
                case .ready:
                    if case .hostPort(let host, let port)? = connection.currentPath?.remoteEndpoint,
                       case .ipv4(let address) = host, port.rawValue == 80 {
                        let text = address.rawValue.map(String.init).joined(separator: ".")
                        if self.found[id] == nil { self.order.append(id) }
                        self.found[id] = CameraConnection(host: text, deviceId: id)
                    }
                    connection.cancel()
                case .failed:
                    connection.cancel()
                default: break
                }
            }
            connection.start(queue: queue)
            // Rozwiązanie adresu nie może blokować wyszukiwania.
            queue.asyncAfter(deadline: .now() + 1.5) { connection.cancel() }
        }

        private func complete() {
            guard !finished else { return }
            finished = true
            browser?.cancel()
            connections.values.forEach { $0.cancel() }
            continuation?.resume(returning: order.compactMap { found[$0] })
            continuation = nil
        }

        private func fail(_ error: Error) {
            guard !finished else { return }
            finished = true
            browser?.cancel()
            connections.values.forEach { $0.cancel() }
            continuation?.resume(throwing: error)
            continuation = nil
        }
    }
}
