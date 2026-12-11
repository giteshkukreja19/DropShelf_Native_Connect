import Foundation

struct RemoteFileEntry: Decodable, Identifiable, Sendable {
    let id: String
    let name: String
    let size: Int64?
    let media: String?
    let folder: String?
    let thumbnail: String?
    var symbol: String { media == "image" ? "photo" : media == "video" ? "film" : "doc" }
}
struct RemoteFileCatalog: Decodable, Sendable {
    let grant: String
    let files: [RemoteFileEntry]
    let expiresIn: Int
    let pending: Bool
    let total: Int?
    let nextOffset: Int?
    let folders: [String]?
}
struct RemoteFileRequest: Decodable, Sendable { let ok: Bool; let request: String }
enum RemoteCatalogFilter: String, CaseIterable, Identifiable {
    case all, media, image, video
    var id: String { rawValue }
    var label: String { switch self { case .all: return "All files"; case .media: return "Gallery"; case .image: return "Photos"; case .video: return "Videos" } }
}
enum RemoteCatalogQuery {
    static func body(device: String, extended: Bool, query: String = "", filter: RemoteCatalogFilter = .all, grant: String? = nil, offset: Int = 0, previews: Bool = false, folder: String? = nil) -> [String: Any] {
        var result: [String: Any] = ["device": device]
        guard extended else { return result }
        result["query"] = String(String.UnicodeScalarView(Array(query.unicodeScalars.filter { $0.value >= 32 }.prefix(100))))
        result["kind"] = filter.rawValue; result["offset"] = max(0,min(50,offset)); result["limit"] = 20
        if let grant { result["grant"] = grant }
        if previews { result["previews"] = true; if let folder { result["folder"] = folder } }
        return result
    }
}

#if canImport(AppKit)
import AppKit
import ImageIO
enum RemotePreviewImage {
    static func decode(_ encoded: String?) -> NSImage? {
        guard let encoded,encoded.utf8.count<=10924,let data=Data(base64Encoded:encoded),data.count<=8192,
              let src=CGImageSourceCreateWithData(data as CFData,[kCGImageSourceShouldCache:false] as CFDictionary),
              let props=CGImageSourceCopyPropertiesAtIndex(src,0,nil) as? [CFString:Any],
              let w=props[kCGImagePropertyPixelWidth] as? Int,let h=props[kCGImagePropertyPixelHeight] as? Int,
              (1...128).contains(w),(1...128).contains(h),
              let cg=CGImageSourceCreateImageAtIndex(src,0,nil) else { return nil }
        return NSImage(cgImage:cg,size:NSSize(width:CGFloat(w),height:CGFloat(h)))
    }
}
#endif
