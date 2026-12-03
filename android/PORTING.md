# Android port map

The iOS workspace builds separate WordPress and Jetpack apps. Some tabs and APIs depend on app brand, site type, or Jetpack feature availability. Android starts with a single self-hosted site, Core REST, and a basic post editor.

| iOS area | Source of truth | Independent Android work |
| --- | --- | --- |
| Login | `WordPress/Classes/Login/{SelfHostedSiteAuthenticator,WordPressDotComAuthenticator}.swift`; `Modules/Sources/WordPressKit/WordPressComRestApi.swift` | WordPress.com OAuth and site discovery; compared with iOS browser sign-in and account/site selection. |
| Sites and Me/settings | `WordPress/Classes/ViewRelated/System/Coordinators/MySitesCoordinator.swift`; `ViewRelated/Blog/` and `ViewRelated/Me/` under `WordPress/Classes/` | Multisite switching, site settings, and Me; compared with iOS site picker, settings, and account transitions. |
| Posts | `WordPress/Classes/ViewRelated/Post/Controllers/PostListViewController.swift`; `WordPress/Classes/Services/PostRepository.swift` | Filters, pages, and post management; compared with iOS status tabs and post actions. |
| Editor | `WordPress/Classes/ViewRelated/CustomPostTypes/PostEditorRouter.swift`; `ViewRelated/{Gutenberg,NewGutenberg,Aztec}/` under `WordPress/Classes/` | Block editing and publishing options; compared with iOS block round-trips and publishing flows. |
| Media | `Modules/Sources/WordPressMediaLibrary/`; `WordPress/Classes/Services/MediaServiceRemoteCoreREST.swift` | Library, upload, and attachments; compared with iOS picking, progress, and insertion. |
| Reader | `WordPress/Classes/Apps/Reader/`; `Modules/Sources/WordPressReader/` | Feed, discovery, and article detail; compared with iOS Reader navigation and content. |
| Notifications | `WordPress/Classes/ViewRelated/Notifications/`; `Modules/Sources/WordPressKit/NotificationSyncServiceRemote.swift` | Inbox/read state first, push separately; compared with iOS notification opening and state changes. |
| Stats | `Modules/Sources/JetpackStats/`; `WordPress/Classes/ViewRelated/Stats/` (legacy Insights) | Traffic chart and totals with day/week/month/year ranges, ranked lists, and all-time and popular-time insights. Open **Stats** from Posts in demo mode, or pass the selected WordPress.com/Jetpack site’s numeric ID, OAuth token, and reporting time zone to `WordPressComStats` and supply it to `PostingViewModel.openStats`. Self-hosted application passwords cannot access this API. Advanced cards, comparisons, custom dates, CSV export, and detail screens are not yet ported. |

Run these tracks in parallel after agreeing on site/session and navigation interfaces. For every track, pair the Android implementation session with a macOS iOS Simulator session that runs the matching WordPress or Jetpack scheme and tests the same cases against the same fixtures or disposable test site. Record intentional platform differences and gaps. Media and editor share an attachment contract; Reader, notifications, and stats can start with fixtures while the WordPress.com OAuth/site-ID contract lands.
