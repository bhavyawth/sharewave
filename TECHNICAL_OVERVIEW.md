# ShareWave — Android P2P File Sharing App
## Technical Architecture & Implementation Overview

**Target:** Android 12+ (minSdk 23, compileSdk 33)  
**Language:** Kotlin + XML layouts  
**Architecture Pattern:** MVVM with LiveData + Kotlin Coroutines  

---

## 1. MAIN ARCHITECTURE & KEY COMPONENTS

### Application Structure
```
com.sharewave.app
├── ShareWaveApplication          (Application singleton - manages global RoomViewModel)
├── activities/                   (UI layer - 6 screens)
├── network/                      (P2P networking core)
├── models/                       (Data classes & enums)
├── adapters/                     (RecyclerView adapters)
└── utils/                        (Utilities: network, file, prefs, QR)
```

### Core Application Class
- **`ShareWaveApplication`**: Entry point; initializes global `RoomViewModel` accessible across all activities
- Uses lazy-loaded singleton pattern for `RoomViewModel`

---

## 2. TECHNOLOGIES & NETWORKING STACK

### Core Technologies Used
| Component | Technology |
|-----------|-----------|
| **P2P Discovery** | Android NSD (Network Service Discovery) - mDNS-based |
| **P2P Connection** | **Standard TCP Sockets** (NOT WiFi Direct) |
| **Message Protocol** | JSON over TCP |
| **File Transfer** | Direct socket streams (buffered I/O, 256KB chunks) |
| **Async Framework** | Kotlin Coroutines (Dispatchers.IO) + LiveData |
| **Threading Model** | SupervisorJob for structured concurrency |
| **QR Code** | ZXing library (for optional manual connection) |
| **Image Handling** | Glide (preview loading) |
| **Serialization** | Gson (JSON) + Kotlin data classes |

### Why Standard TCP Sockets (not WiFi Direct)?
- Simpler implementation without hardware-level WiFi Management Framework
- Works over any local network (WiFi, LAN, Hotspot)
- Cross-platform compatible
- Easier peer discovery via standard network protocols

---

## 3. KEY JAVA/KOTLIN CLASSES & THEIR PURPOSE

### Network Layer (`network/` package)

#### **RoomServer** (TCP Server - Host Role)
```kotlin
class RoomServer(port: Int, hostPeer: Peer)
```
- Runs on a dynamically allocated port (obtained from OS)
- Accepts incoming client connections
- Maintains `ConcurrentHashMap<String, ClientHandler>` for connected peers
- **Emits ServerEvents**: `PeerJoined`, `PeerLeft`, `MessageReceived`, `Error`
- **Handles messages**:
  - `JOIN_ROOM`: Accept new peer, extract avatar, broadcast peer list
  - `PING/PONG`: Keep-alive check
  - `LEAVE_ROOM`: Clean disconnect
  - `KICK_PEER`: Admin removal of peer
  - All other messages: Relay to appropriate peers
- **Scope**: Coroutines with `CoroutineScope(Dispatchers.IO + SupervisorJob())`

**Key Method**: `handleNewClient(socket)` - Parses JOIN_ROOM payload to extract peer info including base64-encoded 64px avatar

---

#### **RoomClient** (TCP Client - Participant Role)
```kotlin
class RoomClient(hostIp, hostPort, selfPeer, joinPayloadBuilder)
```
- Connects to host server via TCP socket
- **Auto-reconnects** with exponential backoff (5 max retries, 2s delays)
- **Emits ClientEvents**: `Connected`, `Disconnected`, `MessageReceived`, `Error`, `Reconnecting`, `KickedByHost`, `ReconnectFailed`
- **Handles incoming messages**:
  - `KICK_PEER`: Detects host-initiated removal
  - `HOST_DISCONNECT`: Host shutdown signal
  - Relayed messages from other peers
- **Join Payload**: Passes custom payload builder (includes peer avatar & info)
- Keep-alive: `tcpNoDelay=true`, `keepAlive=true`

---

#### **RoomDiscoveryService** (NSD-based Discovery)
```kotlin
class RoomDiscoveryService(context: Context)
```
- Uses **Android NSD (mDNS)** to discover & register rooms on local network
- **Service Type**: `_sharewave._tcp.`
- **Registration**: Host registers room with service attributes:
  - `roomName`, `hostName`, `roomId`
  - NSD handles port advertisement
- **Discovery**: Listens for NSD announcements, resolves service IPs
- **IPv4 Filtering**: Skips IPv6 addresses (appends roomMap as discovered)
- **State**: `StateFlow<List<Room>>` for reactive UI updates
- Gracefully handles unavailable NSD (try-catch)

**Public Methods**:
- `registerRoom(room, hostName)` - Host registers availability
- `startDiscovery()` / `stopDiscovery()` - Begin/stop listening for rooms

---

#### **FileTransferManager** (File Transfer Core)
```kotlin
class FileTransferManager(context: Context)
```
- **Two-way transfers**: Send & receive files simultaneously
- **Transfer Events**: `SendProgress`, `ReceiveProgress`, `SendComplete`, `ReceiveComplete`, `Error`, `Cancelled`
- **Send Flow**:
  1. Create `ServerSocket(0)` (OS assigns free port)
  2. Return port to caller (sent in FILE_OFFER message)
  3. Wait for receiver to connect
  4. Send file header: `"${fileName}|${fileSize}\n"` (newline-terminated)
  5. Stream file in 256KB chunks, emit progress (0-100%)
  6. Receiver acknowledges completion
- **Receive Flow**:
  1. Connect to sender's IP:port
  2. Read header line to get filename & size
  3. Stream to `FileOutputStream` in app-specific directory (`ShareWave/Received`)
  4. Calculate progress incrementally
  5. Notify completion with saved file path
- **Cancellation**: `ConcurrentHashMap<String, Socket>` tracks active sockets for instant termination
- **Buffer Size**: 256KB chunks for efficient I/O

**Transfer Header Format**:
```
filename.ext|1234567890\n
[binary file data...]
```

---

#### **RoomViewModel** (Central State Management)
```kotlin
class RoomViewModel(application: Application) : AndroidViewModel
```
- **LiveData observables**:
  - `peers: List<Peer>` - Connected room participants
  - `connectionStatus: ConnectionStatus` - Enum: DISCONNECTED, CONNECTING, CONNECTED_HOST, CONNECTED_CLIENT, RECONNECTING
  - `transfers: List<TransferInfo>` - Active file transfers
  - `incomingFileOffer: IncomingFileOffer?` - Pending file to accept/reject
  - `currentRoom: Room?` - Active room info
  - `isHostRole: Boolean` - True if user is host
  - `kickedEvent`, `hostDisconnectedEvent` - Event signals

- **Manages**:
  - `RoomServer` instance (if host)
  - `RoomClient` instance (if participant)
  - `FileTransferManager` (delegated file transfers)
  - `RoomDiscoveryService` (NSD discovery)

- **Key Methods**:
  - `createRoom(name, port)` - Start server & register via NSD
  - `joinRoom(room)` - Connect as client
  - `leaveRoom()` - Disconnect & cleanup
  - `offerFile(fileItem, peerId, transferId)` - Send FILE_OFFER message + start transfer server
  - `acceptFile(offer)` - Accept incoming file, call receiveFile()
  - `cancelTransfer(transferId)` - Halt transfer, close sockets
  - `broadcastMessage(message)` - Send to all peers
  - `vibrate()` - Trigger phone vibration

- **Avatar Handling**:
  - Encodes self avatar: Bitmap → 64px JPEG → Base64
  - Decodes remote avatars: Base64 → JPEG → cache file
  - Included in JOIN_ROOM & PEER_AVATAR messages

- **Threading**: All coroutines use `viewModelScope` (lifecycle-aware)

---

### Models (`models/Models.kt`)

```kotlin
data class Room(
    val id: String,              // UUID-based identifier
    val name: String,            // Display name
    val hostIp: String,          // Host's local IP
    val port: Int,               // Server socket port
    val participantCount: Int,   // Connected peer count
    val isReachable: Boolean     // Network reachability
)

data class Peer(
    val id: String,              // Peer's UUID
    val name: String,
    val ip: String,
    val port: Int,
    val isConnected: Boolean,    // Connection status
    val isHost: Boolean,         // Is this peer the room host?
    val profilePicturePath: String? // Local file path to avatar
    val profilePicBase64: String?   // Base64-encoded tiny avatar from remote
)

data class FileItem(
    val id: String,
    val name: String,
    val path: String,           // URI string
    val size: Long,
    val mimeType: String,
    val uri: Uri?               // Android URI reference
)
// Computed properties: isImage, isVideo, isAudio, formattedSize()

data class TransferInfo(
    val fileItem: FileItem,
    val peerId: String,
    val peerName: String,
    val isSending: Boolean,     // Direction
    val transferId: String,     // UUID for this transfer
    val progress: Int,          // 0-100%
    val status: TransferStatus, // Enum: PENDING, IN_PROGRESS, COMPLETED, FAILED, CANCELLED
    val errorMessage: String?
)

data class IncomingFileOffer(
    val peerId: String,
    val fileItem: FileItem,
    val transferId: String,
    val senderIp: String,       // Where to pull file from
    val port: Int               // Sender's file server port
)

// Message protocol
data class NetworkMessage(
    val type: MessageType,
    val senderId: String,
    val senderName: String,
    val payload: String = ""    // JSON-encoded data
)

enum class MessageType {
    // Room control
    JOIN_ROOM, LEAVE_ROOM, PEER_LIST,
    // File transfer
    FILE_OFFER, FILE_ACCEPT, FILE_REJECT,
    // Keep-alive
    PING, PONG,
    // Admin
    KICK_PEER, HOST_DISCONNECT,
    // UI feedback
    VIBRATE, ROOM_ANNOUNCE,
    // Metadata
    PEER_AVATAR
}
```

---

### UI Layer (`activities/` package)

#### **Activities Overview**
| Activity | Purpose | Role |
|----------|---------|------|
| **SplashActivity** | 2-3s startup animation, permission init | Launcher |
| **MainActivity** | Room discovery & creation | Main hub |
| **RoomActivity** | In-room peer list, transfer history | Active session |
| **FileTransferActivity** | Progress UI for send/receive | File detail |
| **QRScanActivity** | Scan QR code for manual join | Setup |
| **FilePreviewActivity** | View received files (images, media) | Media viewer |

#### **MainActivity** (Room Discovery)
- **NSD Discovery UI**: Displays list of available rooms (RoomAdapter)
- **Create Room Dialog**: Enter room name → `RoomViewModel.createRoom()`
- **Join Room**: Tap room → `RoomViewModel.joinRoom()` → navigate to RoomActivity
- **Profile Setup**: Edit name, upload avatar (64px thumbnail)
- **Permissions**: Requests WiFi, storage, camera, location, notifications at launch
- **Adapters**: `RoomAdapter` for RecyclerView

#### **RoomActivity** (In-Room Interface)
- **Peer List** (RecyclerView): Shows connected peers with avatars
  - Long-tap peer → File picker → `RoomViewModel.offerFile()`
  - Sends FILE_OFFER message with transfer port
- **Transfer History** (RecyclerView): List of active/completed transfers
  - Progress bars for IN_PROGRESS transfers
  - Tap completed received files → FilePreviewActivity
  - Cancel button for active transfers
- **Toolbar**: Room name, participant count, menu (disconnect, QR share)
- **Foreground Service**: Keeps connection alive when app backgrounds
- **Message Events**: Listens to ViewModel for incoming FILE_OFFER (prompts accept/reject)

#### **FileTransferActivity** (Transfer Progress)
- **Send Mode**: Shows file preview (if image), progress bar, status text
- **Receive Mode**: Shows incoming file details, real-time progress
- **Actions**: Cancel button to abort transfer
- **Completion**: Display link to saved file location

#### **QRScanActivity** (Manual Room Join)
- Uses **ZXing** (camera + barcode decoder)
- Encodes room details: `{"ip":"192.168.1.x", "port":9999, "name":"MyRoom"}`
- Scans QR → decode → auto-join via RoomViewModel

---

### Utilities (`utils/` package)

#### **NetworkUtils**
- **`getLocalIpAddress(context)`**: 
  - Enumerates `NetworkInterface` objects
  - Prioritizes WiFi interfaces (wlan, eth, ap, tiwlan)
  - Returns first private IPv4 (10.x, 172.16-31.x, 192.168.x)
  - Fallback: WifiManager.getConnectionInfo().ipAddress
  - Skips IPv6 addresses

#### **FileUtils**
- **`getFileItemFromUri(context, uri)`**: Extract file metadata (name, size, MIME type) from Android URI
- **`getMimeTypeFromUri(uri)`**: Query MimeTypeMap for content type
- **`saveReceivedFile(context, fileName, inputStream)`**: Save to `ShareWave/Received/` directory with sanitized filename

#### **PrefsManager**
- SharedPreferences wrapper for persistent user data:
  - `userId` (UUID)
  - `userName`
  - `profilePicturePath`

#### **QRUtils**
- Encode room → QR code (using ZXing)
- Decode QR → extract room details

---

## 4. PEER-TO-PEER DISCOVERY & CONNECTION WORKFLOW

### Discovery Flow (NSD-based)
```
User Launches App
    ↓
MainActivity requests permissions
    ↓
MainActivity calls discoveryService.startDiscovery()
    ↓
RoomDiscoveryService registers NSD listener
    ↓
NSD broadcasts "_sharewave._tcp" discovery query
    ↓
Active room hosts respond with service advertisement
    ↓
RoomDiscoveryService resolves each response → extracts hostIp, port, roomName
    ↓
Updates discoveredRooms StateFlow
    ↓
RoomAdapter displays list in UI
```

### Room Creation Flow (Host)
```
User enters room name → taps "Create Room"
    ↓
MainActivity → RoomViewModel.createRoom(name, port=0)
    ↓
RoomViewModel creates RoomServer(port=0)  [OS assigns free port]
    ↓
RoomServer.start() listens for incoming connections
    ↓
RoomViewModel registers room via NSD
    ↓
discoveryService.registerRoom(room, hostName)
    ↓
NSD announces "_sharewave._tcp" service with port
    ↓
RoomViewModel updates isHostRole = true
    ↓
Navigate to RoomActivity
    ↓
ConnectionForegroundService.start() keeps process alive
```

### Join Flow (Client)
```
User selects room from discovered list
    ↓
MainActivity → RoomViewModel.joinRoom(room)
    ↓
RoomViewModel creates RoomClient(hostIp, port, selfPeer)
    ↓
RoomClient.connect() initiates TCP connection to hostIp:port
    ↓
Sends JOIN_ROOM message with payload:
   {
     "name": "Device-XXXX",
     "ip": "192.168.1.100",
     "avatarBase64": "..." (or null)
   }
    ↓
RoomServer.handleNewClient() receives JOIN_ROOM
    ↓
RoomServer extracts peer info from payload
    ↓
RoomServer broadcasts PEER_LIST to all clients
    ↓
RoomViewModel updates peers LiveData
    ↓
RoomActivity displays peer list
    ↓
ConnectionForegroundService.start() keeps connection alive
```

### Connection Loss & Reconnection
- **Client detects disconnect**: Socket read returns null
- **Automatic retry**: Exponential backoff (2s × retry count, max 5 retries)
- **Emits events**: `Reconnecting(attempt, maxAttempts)` → UI shows "Reconnecting..."
- **On success**: `Connected` event → Resume normal operation
- **On failure**: `ReconnectFailed` event → Disconnect from room

---

## 5. FILE TRANSFER IMPLEMENTATION

### File Offer Protocol
```
1. Sender picks file from RoomActivity (long-tap peer)
   ↓
2. RoomViewModel.offerFile(fileItem, peerId, transferId)
   ↓
3. FileTransferManager.sendFile() creates ServerSocket(0)
   ↓
4. Sends FILE_OFFER message:
   {
     "type": "FILE_OFFER",
     "senderId": "peer-uuid",
     "senderName": "Alice",
     "payload": {
       "fileItem": { "name": "photo.jpg", "size": 2048576, ... },
       "transferId": "transfer-uuid",
       "port": 54321  // Sender's file server port
     }
   }
   ↓
5. Receiver gets notification with file details
   ↓
6. User taps "Accept" / "Reject"
```

### File Transfer (TCP Stream)
```
Sender (ServerSocket @ port 54321)
   ↓ accept()
   ↓
Receiver (Socket → 192.168.1.x:54321)
   ↓
Sender writes header: "photo.jpg|2048576\n"
   ↓
Sender streams file in 256KB chunks
   ↓
Receiver reads header line (parse name & size)
   ↓
Receiver writes to FileOutputStream
   ↓
Progress calculated: (bytesReceived / totalSize) * 100
   ↓
FileTransferActivity shows progress bar
   ↓
On completion: File saved to ShareWave/Received/photo.jpg
   ↓
TransferInfo status → COMPLETED
```

### Transfer Cancellation
- User taps "Cancel" button in FileTransferActivity
- `RoomViewModel.cancelTransfer(transferId)`
- Adds transferId to `cancelledTransfers` set
- FileTransferManager detects flag, closes socket
- Emits `TransferEvent.Cancelled`
- TransferInfo status → CANCELLED
- Cleanup: Partial files deleted, sockets closed

---

## 6. PERMISSIONS USED

| Permission | Purpose | Level |
|-----------|---------|-------|
| `INTERNET` | TCP socket communication | Normal |
| `ACCESS_WIFI_STATE` | Get WiFi connection info | Normal |
| `CHANGE_WIFI_STATE` | Enable/disable WiFi (optional) | Normal |
| `ACCESS_NETWORK_STATE` | Query network status | Normal |
| `CHANGE_NETWORK_STATE` | Switch networks | Normal |
| `READ_EXTERNAL_STORAGE` | Access files (Android ≤12) | Dangerous |
| `WRITE_EXTERNAL_STORAGE` | Write received files (Android ≤9) | Dangerous |
| `READ_MEDIA_IMAGES` | Access images (Android 13+) | Dangerous |
| `READ_MEDIA_VIDEO` | Access videos (Android 13+) | Dangerous |
| `READ_MEDIA_AUDIO` | Access audio (Android 13+) | Dangerous |
| `CAMERA` | QR code scanning | Dangerous |
| `ACCESS_FINE_LOCATION` | NSD nearby device discovery | Dangerous |
| `ACCESS_COARSE_LOCATION` | Coarse location for NSD | Dangerous |
| `NEARBY_WIFI_DEVICES` | Explicitly allow WiFi discovery (Android 13+) | Special |
| `VIBRATE` | Haptic feedback (connection events) | Normal |
| `FOREGROUND_SERVICE` | Background connection service | Normal |
| `POST_NOTIFICATIONS` | Foreground service notification | Dangerous |

**Runtime Permission Groups** (Android 6+):
- Storage (READ/WRITE_MEDIA_*)
- Camera
- Location (for NSD)
- Notifications

---

## 7. UI STRUCTURE & MAIN SCREENS

### Layout Files
```
activity_splash.xml          → SplashActivity
activity_main.xml            → MainActivity (discovery UI)
activity_room.xml            → RoomActivity (in-room interface)
activity_file_transfer.xml   → FileTransferActivity (progress screen)
activity_qr_scan.xml         → QRScanActivity (barcode scanner)
activity_file_preview.xml    → FilePreviewActivity (media viewer)

item_room.xml                → RoomAdapter item (discovered room card)
item_peer.xml                → PeerAdapter item (peer in room)
item_transfer.xml            → TransferAdapter item (transfer history)
dialog_input.xml             → Room name input dialog
dialog_qr_code.xml           → QR code display popup
custom_barcode_scanner.xml   → ZXing scanner overlay
```

### MainActivity Screen
```
┌─────────────────────────────────────┐
│ [Avatar]  Device Name               │  (Self card with avatar upload)
├─────────────────────────────────────┤
│ NEARBY ROOMS                        │
├─────────────────────────────────────┤
│ [Room icon] MyRoom      (2/5 peers) │  ← RoomAdapter
│ [Room icon] DeviceXYZ   (1/5 peers) │
└─────────────────────────────────────┘
│ ┌─ Floating Action Button ──┐       │
│ │ + Create Room             │       │
│ └───────────────────────────┘       │
```

### RoomActivity Screen
```
┌──────────────────────────────────────┐
│ 🔙 MyRoom (3 connected)       ⋮      │  (Toolbar with host badge)
├──────────────────────────────────────┤
│ PEERS                                │
├──────────────────────────────────────┤
│ [Avatar] Alice (Host)                │  ← PeerAdapter
│ [Avatar] Bob                         │
│ [Avatar] Charlie                     │
│ [Avatar] You (at bottom)             │
├──────────────────────────────────────┤
│ FILE TRANSFERS                       │
├──────────────────────────────────────┤
│ 📤 photo.jpg  [████████░░] 85%       │  ← TransferAdapter
│                            To: Alice │
│ 📥 video.mp4  [██████████] 100% ✓   │  (Tap to preview/open)
└──────────────────────────────────────┘
```

### FileTransferActivity (Send)
```
┌──────────────────────────────────────┐
│ Sending File                    ✕    │
├──────────────────────────────────────┤
│                                      │
│      [Image Preview if available]   │
│                                      │
├──────────────────────────────────────┤
│ 📄 photo.jpg                         │
│ 2.5 MB                               │
│ To: Alice                            │
│                                      │
│ Waiting for receiver…                │
│ [████████░░░░░░░░░░] 45%            │
│                                      │
│                      [Cancel]        │
└──────────────────────────────────────┘
```

---

## 8. THREADING & ASYNC OPERATIONS

### Coroutine Architecture
```
RoomViewModel (viewModelScope)
├── Server flow job
│   └── RoomServer events collection
│       └── Dispatchers.IO (SupervisorJob)
│           ├── ServerSocket.accept() loop
│           └── Per-client launch { handleNewClient() }
│
├── Client flow job
│   └── RoomClient events collection
│       └── Dispatchers.IO (SupervisorJob)
│           ├── Socket.connect() retry loop
│           └── Socket.read() message pump
│
├── FileTransferManager
│   └── Dispatchers.IO (SupervisorJob)
│       ├── sendFileInternal() with buffered I/O
│       └── receiveFileInternal() with buffered I/O
│
└── Transfer event collection → UI updates (LiveData post on MainThread)
```

### Thread Safety
- **ConcurrentHashMap** for peer/client maps (thread-safe)
- **@Volatile** flag for manual disconnect detection
- **CoroutineScope** with SupervisorJob prevents cascade cancellation
- **MutableSharedFlow** for event broadcasting (non-blocking, buffer=64)
- **LiveData.postValue()** automatically switches to MainThread

### Background Service
- **ConnectionForegroundService**: Service class
- Keeps P2P connection alive when app backgrounded
- Notification: "ShareWave — Connected in 'RoomName'"
- Triggers on: `onStop()` (activity pause)
- Stops on: `onStart()` (activity resume)
- Uses `START_STICKY` to survive kill

---

## 9. NETWORKING & SOCKET COMMUNICATION

### TCP Socket Configuration
```kotlin
// Client connecting
Socket(hostIp, hostPort).also {
    it.keepAlive = true           // Enable TCP keep-alive
    it.tcpNoDelay = true          // Disable Nagle's algorithm (real-time messaging)
    it.soTimeout = 0              // Infinite wait for messages
}

// File transfer buffers
socket.sendBufferSize = CHUNK_SIZE * 2    // 512KB send buffer
socket.receiveBufferSize = CHUNK_SIZE * 2 // 512KB receive buffer
```

### Message Serialization (JSON-based)
```kotlin
// Outgoing message
val msg = NetworkMessage(
    type = MessageType.FILE_OFFER,
    senderId = "uuid-1234",
    senderName = "Alice",
    payload = gson.toJson(offerPayload)
)
val line = gson.toJson(msg)  // Serialize to JSON
writer.println(line)         // Send with newline delimiter

// Incoming message
val line = reader.readLine() // Read until \n
val msg = gson.fromJson(line, NetworkMessage::class.java)
```

### Error Handling & Graceful Shutdown
```kotlin
// Server side
try {
    serverSocket = ServerSocket(port)
    while (isActive) {
        val socket = serverSocket?.accept() ?: break
        launch { handleNewClient(socket) }
    }
} catch (e: Exception) {
    _events.emit(ServerEvent.Error(e.message))
}

// Client side
catch (e: Exception) {
    retries++
    if (retries < maxRetries && !manualDisconnect) {
        _events.emit(ClientEvent.Reconnecting(retries, maxRetries))
        delay(2000L * retries)  // Exponential backoff
    }
}
```

### Message Flow Diagram
```
Sender (Alice)              Network                Receiver (Bob)
│                                                   │
├─ FILE_OFFER msg ────────────────→ RoomServer ────→ RoomViewModel
│  (includes port 54321)          (RelayToClient)   (shows notification)
│                                                   │
│ ← FILE_ACCEPT ─────────────────── RoomServer ←── │ (User taps Accept)
│                                                   │
├─ ServerSocket(54321) ready                        │
│                                                   │
│ ← [Bob connects to Alice:54321] ─────────────→ │
│                                                   │
├─ Send "photo.jpg|2048576\n" ────────────────→ │ (Read header)
│                                                   │
├─ Send file chunks [256KB each] ──────────────→ │ (Write chunks)
│   (emit progress) ────→ UI updates                │
│                                                   │
│ ← Connection closes ─────────────────────────→ │
│   (emit SendComplete)                            │ (Save to disk)
│                                                   │ (emit ReceiveComplete)
│                                                   │
└─ Both UI shows: "Transfer Complete ✓"            │
```

---

## 10. KEY IMPLEMENTATION DETAILS

### Avatar System
**Encoding** (Self):
```kotlin
// In RoomViewModel.encodeSelfAvatar()
1. Load bitmap from file
2. Scale to max 64px
3. Compress to JPEG (quality=60)
4. Encode to Base64 string
5. Include in JOIN_ROOM payload
```

**Decoding** (Remote):
```kotlin
// In RoomViewModel.decodeAndCachePeerAvatar()
1. Decode Base64 string
2. Convert to Bitmap
3. Save to cache file
4. Load into PeerAdapter via Glide
```

### QR Code (Optional Manual Join)
```kotlin
// Encoded in QR:
{
  "ip": "192.168.1.100",
  "port": 9999,
  "name": "MyRoom",
  "id": "room-uuid"
}

// QRScanActivity uses ZXing to decode
// Passes result back to MainActivity
// MainActivity calls RoomViewModel.joinRoom(extractedRoom)
```

### Message Types & Payload Examples

| Type | Sender | Payload | Purpose |
|------|--------|---------|---------|
| `JOIN_ROOM` | Client | `PeerInfo (JSON)` | Connect to room |
| `PEER_LIST` | Server | Array of `Peer` objects | Sync participant list |
| `FILE_OFFER` | Peer A | `FileItem + port` | Offer file to specific peer |
| `FILE_ACCEPT` | Peer B | `transferId` | Accept incoming file |
| `FILE_REJECT` | Peer B | `transferId` | Decline file |
| `PING` | Any | Empty | Keep-alive check |
| `PONG` | Any | Empty | Keep-alive response |
| `KICK_PEER` | Server | `peerId` | Host removes peer |
| `VIBRATE` | Any | Empty | Trigger haptic feedback |
| `PEER_AVATAR` | Any | Base64 image | Update avatar |
| `HOST_DISCONNECT` | Server | Empty | Host shutting down |

---

## 11. DEBUGGING & DEVELOPER NOTES

### Breakpoints for Investigation
1. **Discovery**: `RoomDiscoveryService.onServiceResolved()` → Check resolved IPs
2. **Connection**: `RoomClient.connect()` → Retry logic, socket creation
3. **Message Relay**: `RoomServer.relayMessage()` → Verify broadcast to peers
4. **File Transfer**: `FileTransferManager.sendFileInternal()` → Progress calculations
5. **State Sync**: `RoomViewModel.handleServerEvent()` → Peer list updates

### Common Issues
- **IPv6 Addresses**: Filtered out by NSD resolver (only IPv4)
- **Port Conflicts**: OS assigns dynamic port (port=0) → system chooses
- **Socket Timeouts**: `soTimeout=0` = infinite; set carefully for receive operations
- **Coroutine Cancellation**: SupervisorJob prevents sibling failures
- **Foreground Service**: Must call `startForeground()` within 5s of `startForegroundService()`

### Performance Considerations
- **File Transfer**: 256KB chunks balance memory vs. throughput
- **SharedFlow Buffer**: 64 extra capacity prevents event loss
- **Peer List Update**: Posted to LiveData (MainThread) for UI sync
- **NSD Resolution**: Happens on background thread, not blocking

---

## 12. BUILD & DEPENDENCY STACK

### Gradle Configuration
```gradle
compileSdk 33
minSdk 23
targetSdk 33

// Core Android
androidx.core-ktx:1.9.0
androidx.appcompat:1.6.1
androidx.constraintlayout:2.1.4
androidx.lifecycle:lifecycle-viewmodel-ktx:2.6.1
androidx.activity:activity-ktx:1.6.1

// Coroutines
kotlinx.coroutines-android:1.6.4
kotlinx.coroutines-core:1.6.4

// Serialization
com.google.code.gson:2.10.1

// QR Code
com.google.zxing:core:3.5.1
com.journeyapps:zxing-android-embedded:4.3.0

// Image Loading
com.github.bumptech.glide:glide:4.15.1

// Material Design
com.google.android.material:1.8.0
```

### Build Features
- **View Binding**: Enabled for type-safe layouts
- **Kotlin Compiler**: JVM target 1.8
- **Proguard**: Not enabled (debug build)

---

## SUMMARY TABLE: Technology Mapping

| Aspect | Technology | Why Used |
|--------|-----------|----------|
| **P2P Discovery** | Android NSD (mDNS) | Native, reliable, widely compatible |
| **P2P Connection** | TCP Sockets | Simple, cross-platform, no special permissions |
| **Message Protocol** | JSON over TCP | Human-readable, Gson integration, versioning friendly |
| **File Streaming** | BufferedSocket I/O | Efficient, handles large files, incremental progress |
| **Async Model** | Kotlin Coroutines | Structured concurrency, LiveData integration, cancellation |
| **State Management** | MVVM + LiveData | Lifecycle-aware, reactive, easy testing |
| **UI Threading** | MainThread dispatch | Standard Android pattern, automatic via LiveData |
| **Serialization** | Gson | JSON flexibility, easy payload extension |
| **QR Codes** | ZXing | Proven library, barcode scanning support |
| **Image Preview** | Glide | Efficient loading, caching, memory management |

---

This technical overview matches the **actual production code** in ShareWave and provides the foundation for authentic speaking material about the P2P architecture.
