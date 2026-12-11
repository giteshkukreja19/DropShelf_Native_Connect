import Foundation
@main struct TestV2 {
    static func main() throws {
        let data = try Data(contentsOf: URL(fileURLWithPath: CommandLine.arguments[1]))
        let old = try Data(contentsOf: URL(fileURLWithPath: CommandLine.arguments[2]))
        let v1 = try ConnectManifest.validated(data,expectedVersion:"0.45.0")
        precondition(v1.resolvedPages.count == 4)
        let oldV2 = try ConnectManifestV2.validated(old,expectedVersion:"0.44.0")
        precondition(oldV2 == nil)
        let m = try ConnectManifestV2.validated(data,expectedVersion:"0.45.0")!
        precondition(m.panels.count == 9)
        precondition(m.visiblePanel("batteryPanel",registered:[],engineAPIs:["deviceTelemetryAPI":1]) == nil)
        precondition(m.visiblePanel("batteryPanel",registered:[.deviceBattery],engineAPIs:[:]) == nil)
        precondition(m.visiblePanel("batteryPanel",registered:[.deviceBattery],engineAPIs:["deviceTelemetryAPI":1]) != nil)
        precondition(m.visiblePanel("clipboardHistoryPanel",registered:[.clipboardHistory],engineAPIs:[:]) != nil)
        func reject(_ mutate: (inout [String:Any]) -> Void) throws {
            var outer = try JSONSerialization.jsonObject(with:data) as! [String:Any]
            var ext = outer["uiV2"] as! [String:Any]; mutate(&ext); outer["uiV2"] = ext
            do { _ = try ConnectManifestV2.validated(JSONSerialization.data(withJSONObject:outer),expectedVersion:"0.45.0"); fatalError("invalid manifest accepted") } catch {}
        }
        try reject { $0["engineVersion"] = "0.44.0" }
        try reject { $0["schema"] = true }
        try reject { $0["command"] = "bad" }
        try reject { ext in var s=ext["sections"] as! [[String:Any]]; var c=s[2]["controls"] as! [[String:Any]]; c[2]["capability"]="unknown"; s[2]["controls"]=c; ext["sections"]=s }
        try reject { ext in var s=ext["sections"] as! [[String:Any]]; var c=s[2]["controls"] as! [[String:Any]]; c[2]["url"]="https://example.org"; s[2]["controls"]=c; ext["sections"]=s }
        try reject { ext in var s=ext["sections"] as! [[String:Any]]; var c=s[2]["controls"] as! [[String:Any]]; c.append(c[2]); s[2]["controls"]=c; ext["sections"]=s }
        print("Manifest v2: legacy fallback, capability gates and rejection tests passed")
    }
}
