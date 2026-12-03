# Android port map

The iOS workspace builds separate WordPress and Jetpack apps. Some tabs and APIs depend on app brand, site type, or Jetpack feature availability. Android starts with a single self-hosted site, Core REST, and a basic post editor.

| iOS area | Source of truth | Independent Android work |
| --- | --- | --- |
| Login | `WordPress/Classes/Login/{SelfHostedSiteAuthenticator,WordPressDotComAuthenticator}.swift`; `Modules/Sources/WordPressKit/WordPressComRestApi.swift` | Implemented: WordPress.com browser OAuth, encrypted session storage, site discovery, selection and local sign-out. Android uses a verified HTTPS App Link instead of iOS's callback scheme. Live account and simulator comparison require configured credentials and the callback domain; see [README.md](README.md#sign-in-to-wordpresscom). |
| Sites and Me/settings | `WordPress/Classes/ViewRelated/System/Coordinators/MySitesCoordinator.swift`; `ViewRelated/Blog/` and `ViewRelated/Me/` under `WordPress/Classes/` | Multisite switching, site settings, and Me; compared with iOS site picker, settings, and account transitions. |
| Posts | `WordPress/Classes/ViewRelated/Post/Controllers/PostListViewController.swift`; `WordPress/Classes/Services/PostRepository.swift` | Filters, pages, and post management; compared with iOS status tabs and post actions. |
| Editor | `WordPress/Classes/ViewRelated/CustomPostTypes/PostEditorRouter.swift`; `ViewRelated/{Gutenberg,NewGutenberg,Aztec}/` under `WordPress/Classes/` | Block editing and publishing options; compared with iOS block round-trips and publishing flows. |
| Media | `Modules/Sources/WordPressMediaLibrary/`; `WordPress/Classes/Services/MediaServiceRemoteCoreREST.swift` | Library, upload, and attachments; compared with iOS picking, progress, and insertion. |
| Reader | `WordPress/Classes/Apps/Reader/`; `Modules/Sources/WordPressReader/` | Feed, discovery, and article detail; compared with iOS Reader navigation and content. |
| Notifications | `WordPress/Classes/ViewRelated/Notifications/`; `Modules/Sources/WordPressKit/NotificationSyncServiceRemote.swift` | Android inbox, filters, details, read state and comment actions implemented. Demo uses the iOS UI test's five sample notifications; the live inbox uses the signed-in WordPress.com session. Push, notification settings, unseen badge, and rich detail navigation are separate. |
| Stats | `Modules/Sources/JetpackStats/` | Jetpack stats summaries; compared with iOS date ranges, totals, and empty states. |

Run these tracks in parallel after agreeing on site/session and navigation interfaces. For every track, pair the Android implementation session with a macOS iOS Simulator session that runs the matching WordPress or Jetpack scheme and tests the same cases against the same fixtures or disposable test site. Record intentional platform differences and gaps. Media and editor share an attachment contract; Reader, notifications, and stats can start with fixtures while the WordPress.com OAuth/site-ID contract lands.
