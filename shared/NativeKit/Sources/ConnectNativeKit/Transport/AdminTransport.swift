import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

// The host owns attachment lifetime; the shared client owns wire construction and validation.
final class ConnectLoopbackDelegate: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) { completionHandler(nil) }
}
enum ConnectAdminTransport {
    static func session() -> URLSession {
        let c = URLSessionConfiguration.ephemeral
        c.urlCache = nil; c.requestCachePolicy = .reloadIgnoringLocalCacheData
        c.httpCookieStorage = nil; c.httpShouldSetCookies = false
        c.urlCredentialStorage = nil
        c.connectionProxyDictionary = ["HTTPEnable":false,"HTTPSEnable":false,"SOCKSEnable":false,"ProxyAutoConfigEnable":false,"ProxyAutoDiscoveryEnable":false]
        return URLSession(configuration:c,delegate:ConnectLoopbackDelegate(),delegateQueue:nil)
    }
    static func request(port:Int, token:String, path:String, body:[String:Any]? = nil) throws -> URLRequest {
        guard (1...65535).contains(port), !token.isEmpty, !token.contains(where: { $0.isWhitespace || $0.isNewline }), path.hasPrefix("/"), !path.hasPrefix("//"), !path.contains("#"), !path.contains("\\"), let url = URL(string:"http://127.0.0.1:\(port)\(path)"), url.host == "127.0.0.1", url.port == port, url.scheme == "http", url.user == nil else { throw URLError(.badURL) }
        var r = URLRequest(url:url)
        let fast = ["/status","/clipboard-","/client/","/component/","/ui/","/module-ui-","/remote-files/"].contains { path.hasPrefix($0) } || ["/direct-join","/maintenance/status","/transfer-cancel"].contains(path)
        r.timeoutInterval = fast ? 4 : (["/invite","/approve"].contains(path) ? 10 : 300)
        r.setValue("Bearer \(token)",forHTTPHeaderField:"Authorization")
        if let body = body { r.httpMethod = "POST"; r.setValue("application/json",forHTTPHeaderField:"Content-Type"); r.httpBody = try JSONSerialization.data(withJSONObject:body) }
        return r
    }
    static func validate(_ response:URLResponse, request:URLRequest, data:Data = Data()) throws {
        guard let http = response as? HTTPURLResponse, http.url == request.url else { throw URLError(.redirectToNonExistentLocation) }
        guard http.statusCode == 200 else {
            let detail = (try? JSONSerialization.jsonObject(with:data) as? [String:Any])?["error"] as? String ?? "Request failed"
            throw NSError(domain:"DropShelfConnect",code:http.statusCode,userInfo:[NSLocalizedDescriptionKey:String(detail.prefix(512))])
        }
    }
    static func exchange(_ request:URLRequest, session:URLSession) async throws -> Data {
        let (data,response) = try await session.data(for:request)
        try Task.checkCancellation(); try validate(response,request:request,data:data)
        return data
    }
}
