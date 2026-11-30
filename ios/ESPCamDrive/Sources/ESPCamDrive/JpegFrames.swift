import Foundation

/// Przyrostowy czytnik MJPEG. Uszkodzona klatka nie może rosnąć w buforze bez końca.
struct JpegFrames {
    private let maxBytes: Int
    private var buffer = [UInt8]()
    private var previous = -1
    private var inside = false

    init(maxBytes: Int = 4 * 1024 * 1024) {
        self.maxBytes = maxBytes
        buffer.reserveCapacity(120_000)
    }

    /// Zwraca ukończoną klatkę JPEG, jeśli ten bajt ją zamyka.
    mutating func accept(_ value: UInt8) -> Data? {
        var frame: Data?
        let v = Int(value)
        if previous == 0xFF && v == 0xD8 {
            buffer.removeAll(keepingCapacity: true)
            buffer.append(0xFF)
            buffer.append(0xD8)
            inside = true
        } else if inside {
            buffer.append(value)
            if buffer.count > maxBytes {
                buffer.removeAll(keepingCapacity: true)
                inside = false
            } else if previous == 0xFF && v == 0xD9 {
                frame = Data(buffer)
                buffer.removeAll(keepingCapacity: true)
                inside = false
            }
        }
        previous = v
        return frame
    }

    /// Wszystkie klatki ukończone w tej porcji danych.
    mutating func accept(_ chunk: Data) -> [Data] {
        var frames = [Data]()
        for byte in chunk {
            if let frame = accept(byte) { frames.append(frame) }
        }
        return frames
    }
}
