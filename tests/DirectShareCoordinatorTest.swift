import Foundation
@main struct DirectShareCoordinatorTest {
    @MainActor static func main() async throws {
        let fm=FileManager.default, base=fm.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? fm.removeItem(at:base) }
        let root=base.appendingPathComponent("inbox"), archive=base.appendingPathComponent("archive")
        try ShareInbox.directory(base)
        let target=ShareInbox.Target(id:"trusted",name:"Phone",route:"LAN")
        var epoch=UUID(), targets=[target], busy=false, calls=0, fail=false
        let c=DirectShareCoordinator()
        func make(_ text:String, owner:UUID?=nil) throws -> UUID {
            let id=UUID(),stage=try ShareInbox.makeStage(root,direct:true)
            try ShareInbox.publish(.init(schema:1,id:id,files:[],text:text,direct:.init(host:owner ?? epoch,target:target.id,expires:Date().addingTimeInterval(60))),stage:stage,root:root)
            return id
        }
        func tick(_ hostBusy:Bool=false) -> Task<Void,Never>? {
            c.tick(root:root,archive:archive,epoch:epoch,targets:targets,offers:[],cancelled:[],hostBusy:hostBusy,currentEpoch:{epoch},currentTargets:{targets},setBusy:{busy=$0},queueText:{_,device in
                precondition(device==target.id); calls+=1
                if fail { throw ShareInbox.Failure.invalid }
            },queueFiles:{_,_ in fatalError("unexpected file queue")},report:{_ in},refresh:{})
        }
        func receipt(_ id:UUID) throws -> String { try ShareInbox.load(ShareInbox.Receipt.self,from:ShareInbox.receiptURL(root,id)).state }
        let first=try make("first")
        precondition(tick(true)==nil && calls==0)
        let task=tick()!; precondition(busy && c.busy && tick()==nil)
        await task.value; precondition(!busy && calls==1)
        let firstState=try receipt(first);precondition(firstState=="textQueued")
        precondition(tick()==nil && calls==1)
        let stale=try make("stale",owner:UUID());precondition(tick()==nil)
        let staleState=try receipt(stale);precondition(staleState=="rejected" && calls==1)
        fail=true;let uncertain=try make("ambiguous");await tick()!.value
        let uncertainState=try receipt(uncertain);precondition(uncertainState=="uncertain" && calls==2)
        fail=false;let next=try make("next");await tick()!.value
        let nextState=try receipt(next);precondition(nextState=="textQueued" && calls==3)
        precondition(tick()==nil && calls==3)
        let changed=try make("changed"), changing=tick()!;epoch=UUID();await changing.value
        let changedState=try receipt(changed);precondition(changedState=="rejected" && calls==3)
        targets=[];let offline=try make("offline");precondition(tick()==nil)
        let offlineState=try receipt(offline);precondition(offlineState=="rejected" && calls==3)
        let published=UUID();try ShareInbox.write(ShareInbox.Availability(host:published,at:Date(),targets:[target]),to:ShareInbox.availabilityURL(root))
        c.withdraw(root:root,epoch:UUID());precondition(ShareInbox.available(root)?.targets==[target])
        c.withdraw(root:root,epoch:published);precondition(ShareInbox.available(root)?.targets.isEmpty==true)
        print("DirectShareCoordinator: host-busy, duplicate prevention, stale epoch, uncertain queue, subsequent request, offline rejection passed")
    }
}
