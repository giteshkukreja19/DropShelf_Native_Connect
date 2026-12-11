import Foundation

struct PairRequest: Decodable, Identifiable, Equatable, Sendable { let request: String; let name: String; let pin: String; var id: String { request } }
struct Item: Decodable, Identifiable, Equatable, Sendable { let id: String; let batch: String; let name: String; let path: String?; let size: Int64; let done: Bool; let kind: String?; var owner: String? = nil; var created: Double? = nil; var offset: Int64? = nil; var stalled: Bool? = nil; var transferPaused: Bool? = nil }
struct DirectJoin: Decodable, Equatable, Sendable { let id: String; let device: String; let ssid: String; let mode: String }
struct DirectReturn: Decodable, Sendable { let id: String; let device: String; let ack: Bool }
struct ReturnReceipt: Decodable { let id: String }
struct JoinCredentials: Decodable, Sendable { let ssid: String; let password: String }
struct QueueResult: Decodable { let queued: Int; let batch: String }
struct Ready: Decodable { let adminPort: Int }
struct Invite: Decodable { let code: String; let expiresIn: Int }
