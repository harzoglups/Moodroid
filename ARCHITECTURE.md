# Moodroid Architecture

This document describes the architecture of the Moodroid Android application following Clean Architecture principles.

## Overview

Moodroid is built using **Clean Architecture** with clear separation between domain, data, and presentation layers. The architecture follows modern Android development best practices with Hilt for dependency injection, Kotlin Coroutines for asynchronous operations, and Jetpack Compose for UI.

## System Architecture

**IMPORTANT**: Moodroid is a **remote control application** for Moode Audio Player. It does NOT play audio locally on the Android device.

```
┌──────────────────────────────────────────────────────────────┐
│                    Physical Architecture                      │
│                                                               │
│  Internet (Radio streams)                                     │
│      ↓                                                        │
│  Raspberry Pi (Moode Audio Player)                           │
│      ↓                                                        │
│  DAC → Amplifier → HiFi Speakers                             │
│      ↑                                                        │
│      │ HTTP/WebSocket (control commands)                     │
│      │                                                        │
│  Android Device (Moodroid App)                               │
│      - WebView displays Moode web interface                  │
│      - Captures volume buttons (even in the background)      │
│      - Sends control commands to Raspberry Pi                │
│      - Does NOT play audio locally                           │
│                                                               │
│  Can also be controlled from:                                │
│      - PC (any web browser)                                  │
│      - Other phones (any web browser)                        │
│      - Any device with network access                        │
└──────────────────────────────────────────────────────────────┘
```

### WebView Lifecycle

The app does not play audio itself, so the UI holds no wake lock (only the volume service does, see [Background Volume Control](#background-volume-control)):

- **Persistence**: The WebView is owned by `MoodeWebViewHolder`, created in `MainScreen` above the navigation graph, so opening Settings and coming back does not reload the page
- **Background**: The WebView is paused (`onPause` / `pauseTimers`) when the activity is paused, so the Moode web UI stops polling the server
- **Rotation**: `configChanges` is declared on the activity, so rotating the device neither recreates the activity nor replays the splash screen
- **Note**: Audio playback happens on the Raspberry Pi, not in the Android app

### Audio Format Considerations

- **AAC streams**: Recommended for faster startup and better stability on Moode
- **HLS streams (.m3u8)**: More complex segmented format, may cause slower startup
- The audio format affects the **Raspberry Pi playback**, not the Android app

## Architecture Diagram

```
┌─────────────────────────────────────────────────────────────┐
│                     Presentation Layer                       │
│  ┌─────────────┐  ┌─────────────┐  ┌──────────────────┐    │
│  │   Activity  │  │  Composables│  │   ViewModel      │    │
│  │             │──│             │──│  (StateFlow)     │    │
│  └─────────────┘  └─────────────┘  └──────────────────┘    │
│                                              │               │
└──────────────────────────────────────────────┼───────────────┘
                                               │
┌──────────────────────────────────────────────┼───────────────┐
│                     Domain Layer             │               │
│  ┌────────────────────────────────────────────────────────┐ │
│  │                    Use Cases                           │ │
│  │  • GetSettingsUseCase                                  │ │
│  │  • UpdateUrlUseCase                                    │ │
│  │  • UpdateBackgroundVolumeUseCase                       │ │
│  │  • GetUrlHistoryUseCase / AddUrlToHistoryUseCase      │ │
│  │  • UpdateVolumeStepUseCase / ClearUrlHistoryUseCase   │ │
│  └────────────────────────────────────────────────────────┘ │
│                             │                                │
│  ┌──────────────────────────▼──────────────────────────┐    │
│  │          Repository Interfaces                      │    │
│  │  • SettingsRepository                               │    │
│  │  • MoodeRepository                                  │    │
│  └─────────────────────────────────────────────────────┘    │
│                             │                                │
│  ┌──────────────────────────▼──────────────────────────┐    │
│  │              Domain Models                          │    │
│  │  • Settings                                         │    │
│  │  • ConnectionState                                  │    │
│  │  • Result<T> (sealed class)                         │    │
│  └─────────────────────────────────────────────────────┘    │
└──────────────────────────────────────────────┼───────────────┘
                                               │
┌──────────────────────────────────────────────┼───────────────┐
│                      Data Layer              │               │
│  ┌──────────────────────────────────────────────────────┐   │
│  │          Repository Implementations                  │   │
│  │  • SettingsRepositoryImpl                            │   │
│  │  • MoodeRepositoryImpl                               │   │
│  └──────────────────────┬───────────────────────────────┘   │
│                         │                                    │
│  ┌──────────────────────▼──────────┬─────────────────────┐  │
│  │     Local Data Source           │  Remote Data Source │  │
│  │  • SettingsLocalDataSource      │  • MoodeRemoteDS    │  │
│  │    (DataStore Preferences)      │    (OkHttp)         │  │
│  └─────────────────────────────────┴─────────────────────┘  │
└─────────────────────────────────────────────────────────────┘
```

## Layer Responsibilities

### 1. Presentation Layer

**Location**: `app/src/main/java/com/moode/android/ui/` and `viewmodel/`

#### Components:
- **MainActivity**: Entry point, handles hardware volume buttons
- **Composables**: UI components (MainScreen, WebViewContent, PreferenceComposables)
- **SettingsViewModel**: Manages UI state with StateFlow

#### Responsibilities:
- Render UI using Jetpack Compose
- Handle user interactions
- Observe state from ViewModel
- Display errors via Toast messages

#### Key Features:
- Uses `@HiltViewModel` for dependency injection
- Uses `StateFlow` for reactive state management
- Observes state with `collectAsStateWithLifecycle()`

### 2. Domain Layer

**Location**: `app/src/main/java/com/moode/android/domain/`

#### Components:

##### Use Cases (`domain/usecase/`)
Each use case represents a single business operation:
- `GetSettingsUseCase`: Retrieve user settings
- `UpdateUrlUseCase`: Update Moode server URL
- `UpdateVolumeStepUseCase`: Update volume step size
- `GetUrlHistoryUseCase`: Get URL history
- `AddUrlToHistoryUseCase`: Add URL to history
- `ClearUrlHistoryUseCase`: Clear URL history
- `UpdateBackgroundVolumeUseCase`: Enable or disable background volume control

##### Repository Interfaces (`domain/repository/`)
- `SettingsRepository`: Settings persistence contract
- `MoodeRepository`: Moode server interaction contract

##### Domain Models (`domain/model/`)
- `Settings`: URL, volume step and background volume data class
- `ConnectionState`: Enum (UNKNOWN, CONNECTED, DISCONNECTED)
- `Result<T>`: Sealed class (Success, Error, Loading)

#### Responsibilities:
- Define business logic
- Define repository contracts (interfaces)
- Define domain models
- No Android framework dependencies

### 3. Data Layer

**Location**: `app/src/main/java/com/moode/android/data/`

#### Components:

##### Repository Implementations
- `SettingsRepositoryImpl`: Implements SettingsRepository using DataStore
- `MoodeRepositoryImpl`: Implements MoodeRepository using OkHttp

##### Connection Manager
- `MoodeConnectionManager`: Singleton holding the resolved URL, connection state and server volume. It is shared by the ViewModel and `VolumeControlService`, which outlives the activity

##### Data Sources (`data/source/`)
- **Local**: `SettingsLocalDataSource` - DataStore Preferences for settings
- **Remote**: `MoodeRemoteDataSource` - OkHttp for HTTP requests

#### Responsibilities:
- Implement repository interfaces
- Manage data sources (local and remote)
- Handle data transformations
- Run network operations on IO dispatcher
- Convert exceptions to Result types

### 4. Dependency Injection Layer

**Location**: `app/src/main/java/com/moode/android/di/`

#### Modules:
- `AppModule`: Provides application-level dependencies (Context, OkHttpClient, application CoroutineScope)
- `RepositoryModule`: Binds repository interfaces to implementations

#### Technology:
- Uses **Hilt** for compile-time dependency injection
- `@HiltAndroidApp` on Application class
- `@AndroidEntryPoint` on Activity and Service
- `@HiltViewModel` on ViewModels
- `@Singleton` for app-scoped dependencies

## Data Flow

### Reading Settings
```
UI (Composable)
    ↓ collectAsStateWithLifecycle()
ViewModel (StateFlow)
    ↓ observes
Use Case (GetSettingsUseCase)
    ↓ calls
Repository Interface
    ↓ implements
Repository Implementation
    ↓ uses
Local Data Source (DataStore)
```

### Sending Volume Command
```
User presses volume button
    ↓
App visible: MainActivity.onKeyDown() → ViewModel.sendVolumeCommand()
Otherwise:   MediaSession → VolumeControlService
    ↓
VolumeKeyHandler (one step per press, then a ramp while held)
    ↓
MoodeConnectionManager.stepVolume() / rampVolume()
    ↓
MoodeRepository
    ↓
MoodeRepositoryImpl
    ↓
MoodeRemoteDataSource (withContext(IO))
    ↓
OkHttp HTTP request
    ↓
Result<Unit> (Success/Error)
    ↓ updates
ConnectionState in MoodeConnectionManager
    ↓ observed by
UI updates connection indicator
```

## Background Volume Control

**Location**: `app/src/main/java/com/moode/android/service/`

`VolumeControlService` is a foreground service (type `connectedDevice`) holding a `MediaSession` in remote playback mode, always reported as playing. While the session is active, Android routes the volume keys to its `VolumeProvider`, including with the screen off.

- **Ownership**: the session is active only if the server is connected and no other app is in the foreground. Deactivating it gives the keys back to Android.
- **Foreground app**: `ForegroundAppMonitor` reads `UsageStatsManager` events every second while the screen is on, and not at all while it is off. The launcher, System UI and Moodroid itself do not count as other apps. The check is repeated on each key press to cover the polling delay.
- **Held keys**: with the screen off, Android reports only the press and the release, no repeats. `VolumeKeyHandler` therefore runs its own ramp (10, then 20 points per second, whatever the configured step). As a lost release would raise the volume to its maximum, the ramp needs proof that the key is held (releases known to be reported, or recent repeats) and lasts 7 s at most.
- **Reconnection**: when the server is lost, the service retries after 5 s, then less and less often (up to 60 s), and at once when the network changes.
- **Locks**: a partial wake lock and a Wi-Fi lock are held only while the screen is off and the session is active.
- **Lifecycle**: `MainActivity` starts or stops the service according to the setting each time it becomes visible. Swiping the app away or the notification "Stop" action stops it.

## Key Design Patterns

### 1. Repository Pattern
Abstracts data sources behind interfaces, allowing easy swapping of implementations.

### 2. Use Case Pattern
Encapsulates single business operations, following Single Responsibility Principle.

### 3. Dependency Injection
Uses Hilt for:
- Constructor injection
- Improved testability
- Reduced boilerplate
- Compile-time validation

### 4. Reactive State Management
Uses StateFlow for:
- Type-safe reactive updates
- Lifecycle-aware collection
- No LiveData boilerplate

### 5. Result Pattern
Sealed class for error handling:
```kotlin
sealed class Result<out T> {
    data class Success<T>(val data: T) : Result<T>()
    data class Error(val exception: Exception) : Result<Nothing>()
    data object Loading : Result<Nothing>()
}
```

## Testing Strategy

### Unit Tests
- **Use Cases**: Test business logic in isolation
- **ViewModels**: Test state management with fake repositories
- **Repositories**: Test with fake data sources

### Integration Tests
- **Repository + DataSource**: Test actual DataStore operations
- **Repository + Remote**: Test with mock HTTP server

### UI Tests
- **Composables**: Test with fake ViewModels
- **End-to-End**: Test full user flows

## Benefits of This Architecture

1. **Testability**: Each layer can be tested independently with mocks/fakes
2. **Maintainability**: Clear separation of concerns makes code easier to understand
3. **Scalability**: Easy to add new features without modifying existing code
4. **Flexibility**: Easy to swap implementations (e.g., DataStore → Room)
5. **Type Safety**: Compile-time checks with sealed classes and StateFlow
6. **Modern**: Follows Google's recommended architecture guidelines
7. **Reusability**: Use cases can be reused across different UI components

## Dependencies

### Core
- Kotlin 1.9.10
- Coroutines 1.8.0

### Android
- Jetpack Compose (Material3)
- Lifecycle (ViewModel, StateFlow)
- DataStore Preferences 1.1.1
- Navigation Compose 2.7.7

### Dependency Injection
- Hilt 2.48
- Hilt Navigation Compose 1.2.0

### Network
- OkHttp 4.12.0

### UI
- Compose BOM 2024.06.00
- WebView (AndroidX WebKit 1.11.0)

## Migration Notes

The application was refactored from a basic MVVM structure to Clean Architecture in version 2.0.0. Key changes:

1. **LiveData → StateFlow**: More modern and Kotlin-first
2. **Direct dependencies → Use Cases**: Better separation of concerns
3. **Manual instantiation → Hilt**: Improved DI and testability
4. **Thread/coroutines → Structured concurrency**: Proper IO dispatcher usage
5. **Basic error handling → Result sealed class**: Type-safe error handling

All existing features were preserved during the refactoring.
