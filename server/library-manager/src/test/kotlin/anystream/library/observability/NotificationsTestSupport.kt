package anystream.library.observability

/**
 * Construct a fresh [NotificationBus] + [MediaChangeNotifier] pair for tests.
 * The bus is unobserved so emits are no-ops; the notifier is wired through
 * for any test that wants to verify it doesn't throw.
 */
fun testNotificationBus(): NotificationBus = NotificationBus()

fun testMediaChangeNotifier(bus: NotificationBus = testNotificationBus()): MediaChangeNotifier =
    MediaChangeNotifier(bus)
