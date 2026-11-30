import CoreLocation
import ImageIO

enum PhotoMetadata {
    /// Dopisuje pozycję do EXIF bez ponownej kompresji obrazu.
    /// Zwraca nil, gdy metadanych nie da się zapisać: wywołujący zostawia wtedy oryginał.
    static func writeLocation(_ jpeg: Data, _ location: CLLocation) -> Data? {
        guard let source = CGImageSourceCreateWithData(jpeg as CFData, nil),
              let type = CGImageSourceGetType(source) else { return nil }
        let metadata = CGImageMetadataCreateMutable()
        func set(_ path: String, _ value: String) {
            CGImageMetadataSetValueWithPath(metadata, nil, path as CFString, value as CFString)
        }
        set("exif:GPSLatitude", coordinate(location.coordinate.latitude, positive: "N", negative: "S"))
        set("exif:GPSLongitude", coordinate(location.coordinate.longitude, positive: "E", negative: "W"))
        if location.horizontalAccuracy >= 0 {
            set("exif:GPSHPositioningError", String(format: "%.0f/1", location.horizontalAccuracy.rounded()))
        }
        let output = NSMutableData()
        guard let destination = CGImageDestinationCreateWithData(output, type, 1, nil) else { return nil }
        let options = [kCGImageDestinationMetadata: metadata,
                       kCGImageDestinationMergeMetadata: true] as CFDictionary
        var error: Unmanaged<CFError>?
        guard CGImageDestinationCopyImageSource(destination, source, options, &error) else { return nil }
        return output as Data
    }

    /// Format XMP-exif: stopnie, minuty dziesiętne i półkula, np. "52,13.782000N".
    private static func coordinate(_ value: Double, positive: String, negative: String) -> String {
        let absolute = abs(value)
        let degrees = Int(absolute)
        let minutes = (absolute - Double(degrees)) * 60
        return String(format: "%d,%.6f%@", degrees, minutes, value >= 0 ? positive : negative)
    }

    /// Pozycja początkowa filmu w formacie ISO 6709, np. "+52.2297+021.0122/".
    static func iso6709(_ location: CLLocation) -> String {
        String(format: "%+08.4f%+09.4f/", location.coordinate.latitude, location.coordinate.longitude)
    }
}
