import Foundation
@main struct Tests {
    static func require(_ condition: Bool, _ detail: String) { if !condition { fatalError(detail) } }
    static func rejected(_ label: String, _ action: () throws -> Void) { do { try action(); fatalError("Expected rejection: " + label) } catch {} }
    static func main() throws {
        let fm=FileManager.default, base=fm.temporaryDirectory.appendingPathComponent(UUID().uuidString), root=base.appendingPathComponent("inbox"), archive=base.appendingPathComponent("archive")
        try ShareInbox.directory(base);defer { try? fm.removeItem(at:base) }
        let src=base.appendingPathComponent("hello.txt");try Data("hello".utf8).write(to:src)
        let stage=try ShareInbox.makeStage(root), id=UUID()
        let (name,size)=try ShareInbox.copyFile(src,into:stage,names:[],used:0);require(size==5,"size")
        let (name2,_)=try ShareInbox.copyFile(src,into:stage,names:[name],used:size);require(name2 != name,"duplicate names")
        let caseSrc=base.appendingPathComponent("HELLO.txt"); if !fm.fileExists(atPath:caseSrc.path) { try Data("case".utf8).write(to:caseSrc); let (caseName,_)=try ShareInbox.copyFile(caseSrc,into:stage,names:[name,name2],used:size*2); require(caseName.lowercased() != name.lowercased(),"case-folded collision"); try fm.removeItem(at:stage.appendingPathComponent(caseName)) }
        let batch=ShareInbox.Batch(schema:1,id:id,files:[name,name2],text:nil)
        try ShareInbox.publish(batch,stage:stage,root:root)
        rejected("second pending") { _ = try ShareInbox.makeStage(root) }
        rejected("wrong batch") { _ = try ShareInbox.importBatch(root,to:archive,expected:UUID()) }
        let (_,urls)=try ShareInbox.importBatch(root,to:archive,expected:id)
        let original=try Data(contentsOf:src);for url in urls { let content=try Data(contentsOf:url);require(content==original,"file bytes") }
        let (_,retried)=try ShareInbox.importBatch(root,to:archive,expected:id);require(retried==urls,"idempotent import after interruption")
        rejected("wrong discard") { try ShareInbox.discard(root,expected:UUID()) }
        try ShareInbox.discard(root,expected:id);require(fm.fileExists(atPath:urls[0].path),"retained queued bytes")
        let stage2=try ShareInbox.makeStage(root);let textID=UUID();try ShareInbox.publish(.init(schema:1,id:textID,files:[],text:"hello"),stage:stage2,root:root)
        let textBatch=try ShareInbox.read(ShareInbox.pending(root));require(textBatch.text=="hello","text")
        let (archivedText,_)=try ShareInbox.importBatch(root,to:archive,expected:textID);require(archivedText.text=="hello","text archive")
        try ShareInbox.discard(root,expected:textID)
        let stage3=try ShareInbox.makeStage(root)
        rejected("empty batch") { try ShareInbox.publish(.init(schema:1,id:UUID(),files:[],text:nil),stage:stage3,root:root) }
        rejected("traversal") { try ShareInbox.publish(.init(schema:1,id:UUID(),files:["../hello.txt"],text:nil),stage:stage3,root:root) }
        rejected("mixed batch") { try ShareInbox.publish(.init(schema:1,id:UUID(),files:["hello.txt"],text:"hello"),stage:stage3,root:root) }
        rejected("over budget") { _ = try ShareInbox.copyFile(src,into:stage3,names:[],used:ShareInbox.maxBytes) }
        let symlink=base.appendingPathComponent("link.txt");try fm.createSymbolicLink(at:symlink,withDestinationURL:src)
        rejected("symlink") { _ = try ShareInbox.copyFile(symlink,into:stage3,names:[],used:0) }
        try fm.removeItem(at:stage3)
        let host=UUID(), other=UUID(), now=Date()
        let target=ShareInbox.Target(id:"phoneA",name:"Phone",route:"Bluetooth")
        let intent=ShareInbox.Intent(host:host,target:target.id,expires:now.addingTimeInterval(60))
        require(ShareInbox.authorized(intent,host:host,targets:[target],now:now),"valid direct intent")
        require(!ShareInbox.authorized(intent,host:host,targets:[target,target],now:now),"ambiguous target")
        require(!ShareInbox.authorized(intent,host:other,targets:[target],now:now),"old host")
        require(!ShareInbox.authorized(intent,host:host,targets:[],now:now),"offline target")
        require(!ShareInbox.authorized(intent,host:host,targets:[target],now:now.addingTimeInterval(61)),"expired")
        let av=ShareInbox.Availability(host:host,at:now,targets:[target]);try ShareInbox.write(av,to:ShareInbox.availabilityURL(root))
        require(ShareInbox.available(root,now:now)?.targets==[target],"fresh status")
        require(ShareInbox.available(root,now:now.addingTimeInterval(16))==nil,"stale status")
        let stage4=try ShareInbox.makeStage(root), directID=UUID()
        let (directName,_)=try ShareInbox.copyFile(src,into:stage4,names:[],used:0)
        try ShareInbox.publish(.init(schema:1,id:directID,files:[directName],text:nil,direct:intent),stage:stage4,root:root)
        rejected("wrong claim") { try ShareInbox.claim(root,expected:UUID()) }
        try ShareInbox.claim(root,expected:directID);require(ShareInbox.claimed(root,expected:directID),"durable claim")
        rejected("duplicate claim") { try ShareInbox.claim(root,expected:directID) }
        let (directBatch,directURLs)=try ShareInbox.importBatch(root,to:archive,expected:directID)
        require(directBatch.direct==intent,"archive preserves chosen target")
        let receipt=ShareInbox.Receipt(id:directID,state:"queued",detail:"Waiting",engineBatch:"engineBatch",count:1,delivered:0)
        try ShareInbox.write(receipt,to:ShareInbox.receiptURL(root,directID))
        let saved=try ShareInbox.load(ShareInbox.Receipt.self,from:ShareInbox.receiptURL(root,directID));require(saved.engineBatch=="engineBatch" && saved.delivered==0,"queue receipt not delivery")
        try ShareInbox.discard(root,expected:directID);require(fm.fileExists(atPath:directURLs[0].path),"direct queue source retained")
        // Legacy pending does not block concurrent direct requests.
        let legacyStage=try ShareInbox.makeStage(root), legacyID=UUID()
        try ShareInbox.publish(.init(schema:1,id:legacyID,files:[],text:"old manual import"),stage:legacyStage,root:root)
        let first=UUID(), second=UUID()
        let firstStage=try ShareInbox.makeStage(root,direct:true), secondStage=try ShareInbox.makeStage(root,direct:true)
        try ShareInbox.publish(.init(schema:1,id:first,files:[],text:"first",direct:intent),stage:firstStage,root:root)
        try ShareInbox.publish(.init(schema:1,id:second,files:[],text:"second",direct:intent),stage:secondStage,root:root)
        try ShareInbox.claim(root,expected:first)
        let pendingBatches=try ShareInbox.directBatches(root);require(pendingBatches.count==2,"two independent requests")
        let orphan=try ShareInbox.recoverClaim(root,batch:pendingBatches.first(where:{$0.id==first})!);require(orphan.state=="uncertain","crash never auto requeues")
        rejected("orphan remains claimed") { try ShareInbox.claim(root,expected:first) }
        try ShareInbox.claim(root,expected:second)
        let (secondImported,_)=try ShareInbox.importBatch(root,to:archive,expected:second);require(secondImported.text=="second","new request unaffected")
        try ShareInbox.discard(root,expected:second)
        let retained=try ShareInbox.read(ShareInbox.pending(root));require(retained.id==legacyID,"legacy data preserved")
        let remaining=try ShareInbox.directBatches(root);require(remaining.map(\.id)==[first],"only uncertain request retained")
        let restored=try ShareInbox.queuedReceipts(root)
        require(restored[directID]?.engineBatch=="engineBatch","receipt recovery after discard")
        let recovered=restored[directID]!
        let missing=ShareInbox.reconcile(recovered,items:[],cancelled:false)
        require(missing.state=="queued" && missing.delivered==0,"missing history never implies delivery")
        let delivered=ShareInbox.reconcile(recovered,items:[.init(id:"one",done:true)],cancelled:false)
        require(delivered.state=="delivered" && delivered.delivered==1,"verified delivery after restart")
        let cancelled=ShareInbox.reconcile(recovered,items:[],cancelled:true)
        require(cancelled.state=="cancelled","engine cancellation")
        let pair=ShareInbox.Receipt(id:UUID(),state:"queued",detail:"Waiting",engineBatch:"batch2",count:2,delivered:1)
        let duplicate=ShareInbox.reconcile(pair,items:[.init(id:"a",done:true),.init(id:"a",done:true)],cancelled:false)
        require(duplicate.state=="queued" && duplicate.delivered==1,"duplicate history cannot prove delivery")
        let old=ShareInbox.reconcile(pair,items:[.init(id:"a",done:false),.init(id:"b",done:false)],cancelled:false)
        require(old.delivered==1,"no progress regression")
        try ShareInbox.write(delivered,to:ShareInbox.receiptURL(root,directID))
        let afterDelivery=try ShareInbox.queuedReceipts(root)
        require(afterDelivery[directID]==nil,"terminal receipt excluded")
        let wrongID=UUID();try ShareInbox.write(pair,to:ShareInbox.receiptURL(root,wrongID))
        let afterMismatch=try ShareInbox.queuedReceipts(root)
        require(afterMismatch[wrongID]==nil,"mismatched receipt rejected")
        print("PASS: durable receipt reattachment, monotonic progress, missing and duplicate history, cancellation")
        print("PASS: Share inbox integrity, stale host/target rejection, durable exclusive claim, receipt semantics and recovery")
    }
}
