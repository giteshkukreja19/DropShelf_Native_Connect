import Foundation
@main struct ManifestStrictTest {
 static func main() throws {
    let file=URL(fileURLWithPath:CommandLine.arguments[1]); let bytes=try Data(contentsOf:file);let base=try JSONSerialization.jsonObject(with:bytes) as! [String:Any];let v=base["engineVersion"] as! String
    if CommandLine.arguments.contains("--reject") {
        do { _=try ConnectManifest.validated(bytes,expectedVersion:v);fatalError("accepted incompatible historical manifest") } catch { print("Correctly rejected historical inconsistent manifest",v);return }
    }
    _=try ConnectManifest.validated(bytes,expectedVersion:v)
    func rejects(_ b:Data) { do { _=try ConnectManifest.validated(b,expectedVersion:v);fatalError("accepted invalid input") } catch {} }
    let text=String(decoding:bytes,as:UTF8.self)
    rejects(Data(("{\"schema\":1,"+text.dropFirst()).utf8))
    for bad:Any in [true,2.0,NSNull()] { var o=base;o["schema"]=bad;rejects(try JSONSerialization.data(withJSONObject:o)) }
    var o=base;o["command"]="unsafe";rejects(try JSONSerialization.data(withJSONObject:o))
    if var ext=base["uiV2"] as? [String:Any],var sections=ext["sections"] as? [[String:Any]] {
        var changed=false
        for i in sections.indices { var controls=sections[i]["controls"] as! [[String:Any]];if let j=controls.firstIndex(where:{$0["kind"] as? String == "capability"}) { controls[j]["action"]="host.openLogs";sections[i]["controls"]=controls;changed=true;break } }
        if changed { ext["sections"]=sections;o=base;o["uiV2"]=ext;rejects(try JSONSerialization.data(withJSONObject:o)) }
    }
    print("Strict manifest accepted authentic-format fixture and rejected malformed variants",v)
 }
}
