package ee.schimke.composeai.uibuilder

import de.infix.testBalloon.framework.core.TestConfig
import de.infix.testBalloon.framework.core.testScope
import de.infix.testBalloon.framework.core.testSuite
import ee.schimke.composeai.uibuilder.editor.CommentNotificationHost
import ee.schimke.composeai.uibuilder.editor.CommentNotificationsController
import ee.schimke.composeai.uibuilder.editor.CommentNotificationsState
import ee.schimke.composeai.uibuilder.editor.PushAvailability
import ee.schimke.composeai.uibuilder.editor.PushEnvironment
import ee.schimke.composeai.uibuilder.editor.PushHttpResponse
import ee.schimke.composeai.uibuilder.editor.PushPermission
import ee.schimke.composeai.uibuilder.editor.PushSubscriptionInfo
import ee.schimke.composeai.uibuilder.editor.UnavailableCommentNotificationHost
import ee.schimke.composeai.uibuilder.editor.isIosDevice
import ee.schimke.composeai.uibuilder.editor.pushAvailability
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * "Notify me about replies" against a scripted browser and server, pinning compose-preview-server's
 * rules (`serve-web/src/push/settings.ts`): when the switch is hidden, what re-posting an existing
 * subscription on load decides, that turning on keeps other kinds, and that only a click prompts
 * for permission.
 */
val CommentNotificationsControllerTest by
  testSuite(testConfig = TestConfig.testScope(isEnabled = false)) {
    test("hidden when not hosted by the server") {
      val host =
        CommentNotificationsControllerFakeHost(environment = READY.copy(hostedByServer = false))
      val controller = CommentNotificationsController(host)
      controller.load()
      assertEquals(CommentNotificationsState.Hidden, controller.state.value)
      assertTrue(host.calls.isEmpty(), "nothing is asked of a server that is not there")
    }

    test("hidden on an insecure origin or without push manager") {
      for (environment in
        listOf(READY.copy(isSecureContext = false), READY.copy(hasPushManager = false))) {
        val controller =
          CommentNotificationsController(
            CommentNotificationsControllerFakeHost(environment = environment),
          )
        controller.load()
        assertEquals(CommentNotificationsState.Hidden, controller.state.value, "$environment")
      }
    }

    test("hidden when the server has no key") {
      // Push turned off on the server, or a static host: the key route is not there.
      val host =
        CommentNotificationsControllerFakeHost().apply { respond("GET", "/api/push/key", 404) }
      val controller = CommentNotificationsController(host)
      controller.load()
      assertEquals(CommentNotificationsState.Hidden, controller.state.value)
    }

    test("hidden when signed out") {
      val host =
        CommentNotificationsControllerFakeHost().apply {
          respond("GET", "/api/push/preferences", 401)
        }
      val controller = CommentNotificationsController(host)
      controller.load()
      assertEquals(CommentNotificationsState.Hidden, controller.state.value)
    }

    test("hidden on the jvm and in previews") {
      val controller = CommentNotificationsController(UnavailableCommentNotificationHost)
      controller.load()
      assertEquals(CommentNotificationsState.Hidden, controller.state.value)
    }

    test("off when available and never asks on load") {
      val host = CommentNotificationsControllerFakeHost()
      val controller = CommentNotificationsController(host)
      controller.load()
      assertEquals(CommentNotificationsState.Toggle(on = false), controller.state.value)
      assertEquals(0, host.permissionRequests)
      assertFalse(host.calls.any { it.startsWith("subscribe") })
    }

    test("blocked when permission was denied") {
      val host = CommentNotificationsControllerFakeHost(permission = PushPermission.Denied)
      val controller = CommentNotificationsController(host)
      controller.load()
      assertTrue(controller.state.value is CommentNotificationsState.Blocked)
      assertEquals(0, host.permissionRequests)
    }

    test("ios tab gets the install hint") {
      val host =
        CommentNotificationsControllerFakeHost(
          environment =
            READY.copy(
              hasPushManager = false,
              hasNotification = false,
              userAgent = IPHONE_SAFARI,
              maxTouchPoints = 5,
            ),
        )
      val controller = CommentNotificationsController(host)
      controller.load()
      assertEquals(CommentNotificationsState.InstallFirst, controller.state.value)
    }

    test("ios hint is also hidden when there is no key") {
      val host =
        CommentNotificationsControllerFakeHost(
            environment = READY.copy(hasPushManager = false, userAgent = IPHONE_SAFARI),
          )
          .apply {
            respond("GET", "/api/push/key", 404)
          }
      val controller = CommentNotificationsController(host)
      controller.load()
      assertEquals(CommentNotificationsState.Hidden, controller.state.value)
    }

    test("availability mirrors serve web") {
      assertEquals(PushAvailability.Ready, pushAvailability(READY))
      assertEquals(PushAvailability.Insecure, pushAvailability(READY.copy(isSecureContext = false)))
      assertEquals(
        PushAvailability.InstallFirst,
        pushAvailability(READY.copy(hasPushManager = false, userAgent = IPHONE_SAFARI)),
      )
      // Installed to the Home Screen but still without push: an iOS older than 16.4.
      assertEquals(
        PushAvailability.Unsupported,
        pushAvailability(
          READY.copy(hasPushManager = false, userAgent = IPHONE_SAFARI, standalone = true),
        ),
      )
      // The iPad that says it is a Mac.
      assertTrue(isIosDevice(IPAD_AS_MAC, maxTouchPoints = 5))
      assertFalse(isIosDevice(IPAD_AS_MAC, maxTouchPoints = 0))
    }

    test("existing subscription is reposted without kinds before showing on") {
      val host =
        CommentNotificationsControllerFakeHost(
            permission = PushPermission.Granted,
            subscription = SUBSCRIPTION,
          )
          .apply {
            respond(
              "POST",
              "/api/push/subscribe",
              201,
              """{"kinds":["mentions","replies"],"devices":1}""",
            )
          }
      val controller = CommentNotificationsController(host)
      controller.load()
      assertEquals(CommentNotificationsState.Toggle(on = true), controller.state.value)
      val post = host.bodies.getValue("POST /api/push/subscribe").single()
      val json = Json.parseToJsonElement(post).jsonObject
      assertEquals(SUBSCRIPTION.endpoint, json.getValue("endpoint").jsonPrimitive.content)
      assertNull(json["kinds"], "a rebind keeps the person's own kinds")
    }

    test("existing subscription for other kinds shows off") {
      val host =
        CommentNotificationsControllerFakeHost(
            permission = PushPermission.Granted,
            subscription = SUBSCRIPTION,
          )
          .apply {
            respond("POST", "/api/push/subscribe", 201, """{"kinds":["reviews"],"devices":1}""")
          }
      val controller = CommentNotificationsController(host)
      controller.load()
      assertEquals(CommentNotificationsState.Toggle(on = false), controller.state.value)
    }

    test("a refused rebind unsubscribes") {
      val host =
        CommentNotificationsControllerFakeHost(
            permission = PushPermission.Granted,
            subscription = SUBSCRIPTION,
          )
          .apply {
            respond("POST", "/api/push/subscribe", 422, """{"error":"too many devices"}""")
          }
      val controller = CommentNotificationsController(host)
      controller.load()
      val state = controller.state.value as CommentNotificationsState.Toggle
      assertFalse(state.on)
      assertTrue(state.message!!.contains("too many devices"))
      assertNull(host.subscription, "a 4xx ends the subscription in the browser too")
    }

    test("a signed out rebind unsubscribes and hides") {
      val host =
        CommentNotificationsControllerFakeHost(
            permission = PushPermission.Granted,
            subscription = SUBSCRIPTION,
          )
          .apply {
            respond("POST", "/api/push/subscribe", 401)
          }
      val controller = CommentNotificationsController(host)
      controller.load()
      assertEquals(CommentNotificationsState.Hidden, controller.state.value)
      assertNull(host.subscription)
    }

    testSuite("a server error on rebind keeps the subscription") {
      for (status in listOf(503, 0)) {
        test("$status") {
          val host =
            CommentNotificationsControllerFakeHost(
                permission = PushPermission.Granted,
                subscription = SUBSCRIPTION,
              )
              .apply {
                respond("POST", "/api/push/subscribe", status)
              }
          val controller = CommentNotificationsController(host)
          controller.load()
          val state = controller.state.value as CommentNotificationsState.Toggle
          assertFalse(state.on)
          assertTrue(state.message!!.startsWith("Could not confirm"), "$status")
          assertEquals(SUBSCRIPTION, host.subscription, "a $status is not a refusal")
        }
      }
    }

    test("turning on asks first and keeps the other kinds") {
      val host =
        CommentNotificationsControllerFakeHost().apply {
          respond("GET", "/api/push/preferences", 200, """{"kinds":["reviews"],"devices":1}""")
          respond(
            "POST",
            "/api/push/subscribe",
            201,
            """{"kinds":["mentions","replies","reviews"],"devices":2}""",
          )
        }
      val controller = CommentNotificationsController(host)
      controller.load()
      host.permissionAnswer = PushPermission.Granted
      host.calls.clear()
      controller.toggle()
      assertEquals(CommentNotificationsState.Toggle(on = true), controller.state.value)
      assertEquals("requestPermission", host.calls.first(), "the prompt comes before anything else")
      assertEquals("subscribe $KEY", host.calls.first { it.startsWith("subscribe") })
      val kinds =
        Json.parseToJsonElement(host.bodies.getValue("POST /api/push/subscribe").single())
          .jsonObject
          .getValue("kinds")
          .jsonArray
          .map { it.jsonPrimitive.content }
      assertEquals(listOf("mentions", "replies", "reviews"), kinds)
    }

    test("turning on with no device yet is only replies") {
      // With nothing subscribed the server answers its default — every kind — which nobody chose.
      val host =
        CommentNotificationsControllerFakeHost().apply {
          respond(
            "GET",
            "/api/push/preferences",
            200,
            """{"kinds":["mentions","replies","reviews"],"devices":0}""",
          )
          respond(
            "POST",
            "/api/push/subscribe",
            201,
            """{"kinds":["mentions","replies"],"devices":1}""",
          )
        }
      val controller = CommentNotificationsController(host)
      controller.load()
      host.permissionAnswer = PushPermission.Granted
      controller.toggle()
      val kinds =
        Json.parseToJsonElement(host.bodies.getValue("POST /api/push/subscribe").single())
          .jsonObject
          .getValue("kinds")
          .jsonArray
          .map { it.jsonPrimitive.content }
      assertEquals(listOf("mentions", "replies"), kinds)
    }

    test("turning on an existing subscription for reviews adds replies with put") {
      val host =
        CommentNotificationsControllerFakeHost(
            permission = PushPermission.Granted,
            subscription = SUBSCRIPTION,
          )
          .apply {
            respond("POST", "/api/push/subscribe", 201, """{"kinds":["reviews"],"devices":1}""")
            respond(
              "PUT",
              "/api/push/preferences",
              200,
              """{"kinds":["mentions","replies","reviews"],"devices":1}""",
            )
          }
      val controller = CommentNotificationsController(host)
      controller.load()
      host.permissionAnswer = PushPermission.Granted
      controller.toggle()
      assertEquals(CommentNotificationsState.Toggle(on = true), controller.state.value)
      val put = host.bodies.getValue("PUT /api/push/preferences").single()
      assertEquals("""{"kinds":["mentions","replies","reviews"]}""", put)
      assertFalse(host.calls.any { it.startsWith("subscribe") })
    }

    test("denying the prompt shows blocked") {
      val host = CommentNotificationsControllerFakeHost()
      val controller = CommentNotificationsController(host)
      controller.load()
      host.permissionAnswer = PushPermission.Denied
      controller.toggle()
      assertTrue(controller.state.value is CommentNotificationsState.Blocked)
      assertTrue(host.bodies.isEmpty(), "nothing is sent after a refusal")
    }

    test("a failed subscribe post unsubscribes the browser") {
      val host =
        CommentNotificationsControllerFakeHost().apply {
          respond("POST", "/api/push/subscribe", 422, """{"error":"bad endpoint"}""")
        }
      val controller = CommentNotificationsController(host)
      controller.load()
      host.permissionAnswer = PushPermission.Granted
      controller.toggle()
      val state = controller.state.value as CommentNotificationsState.Toggle
      assertFalse(state.on)
      assertTrue(state.message!!.contains("bad endpoint"))
      assertNull(host.subscription)
    }

    test("turning off deletes the subscription and retains the shared worker") {
      val host =
        CommentNotificationsControllerFakeHost(
            permission = PushPermission.Granted,
            subscription = SUBSCRIPTION,
          )
          .apply {
            respond(
              "POST",
              "/api/push/subscribe",
              201,
              """{"kinds":["mentions","replies"],"devices":1}""",
            )
          }
      val controller = CommentNotificationsController(host)
      controller.load()
      controller.toggle()
      assertEquals(CommentNotificationsState.Toggle(on = false), controller.state.value)
      assertEquals(
        """{"endpoint":"${SUBSCRIPTION.endpoint}"}""",
        host.bodies.getValue("DELETE /api/push/subscribe").single(),
      )
      assertNull(host.subscription)
      assertFalse("unregisterWorker" in host.calls)
      assertEquals(0, host.permissionRequests, "turning off never prompts")
    }

    test("unauthorized turn off unsubscribes and retains the shared worker") {
      val host =
        CommentNotificationsControllerFakeHost(
            permission = PushPermission.Granted,
            subscription = SUBSCRIPTION,
          )
          .apply {
            respond(
              "POST",
              "/api/push/subscribe",
              201,
              """{"kinds":["mentions","replies"],"devices":1}""",
            )
            respond("DELETE", "/api/push/subscribe", 401)
          }
      val controller = CommentNotificationsController(host)
      controller.load()
      controller.toggle()
      assertEquals(CommentNotificationsState.Hidden, controller.state.value)
      assertNull(host.subscription)
      assertFalse("unregisterWorker" in host.calls)
    }

    test("turning off keeps reviews and the subscription") {
      val host =
        CommentNotificationsControllerFakeHost(
            permission = PushPermission.Granted,
            subscription = SUBSCRIPTION,
          )
          .apply {
            respond(
              "POST",
              "/api/push/subscribe",
              201,
              """{"kinds":["mentions","replies","reviews"],"devices":1}""",
            )
            respond("PUT", "/api/push/preferences", 200, """{"kinds":["reviews"],"devices":1}""")
          }
      val controller = CommentNotificationsController(host)
      controller.load()
      controller.toggle()
      assertEquals(CommentNotificationsState.Toggle(on = false), controller.state.value)
      assertEquals(
        """{"kinds":["reviews"]}""",
        host.bodies.getValue("PUT /api/push/preferences").single(),
      )
      assertNotNull(host.subscription)
      assertFalse("DELETE /api/push/subscribe" in host.bodies)
    }

    test("only one of replies and mentions shows off and the click adds the other") {
      val host =
        CommentNotificationsControllerFakeHost(
            permission = PushPermission.Granted,
            subscription = SUBSCRIPTION,
          )
          .apply {
            respond("POST", "/api/push/subscribe", 201, """{"kinds":["replies"],"devices":1}""")
            respond(
              "PUT",
              "/api/push/preferences",
              200,
              """{"kinds":["mentions","replies"],"devices":1}""",
            )
          }
      val controller = CommentNotificationsController(host)
      controller.load()
      assertEquals(CommentNotificationsState.Toggle(on = false), controller.state.value)
      host.permissionAnswer = PushPermission.Granted
      controller.toggle()
      assertEquals(CommentNotificationsState.Toggle(on = true), controller.state.value)
      assertEquals(
        """{"kinds":["mentions","replies"]}""",
        host.bodies.getValue("PUT /api/push/preferences").single(),
      )
      assertFalse("DELETE /api/push/subscribe" in host.bodies)
    }

    test("a signed out preferences save removes the browser subscription") {
      val host =
        CommentNotificationsControllerFakeHost(
            permission = PushPermission.Granted,
            subscription = SUBSCRIPTION,
          )
          .apply {
            respond(
              "POST",
              "/api/push/subscribe",
              201,
              """{"kinds":["mentions","replies","reviews"],"devices":1}""",
            )
            respond("PUT", "/api/push/preferences", 401)
          }
      val controller = CommentNotificationsController(host)
      controller.load()
      controller.toggle()
      assertEquals(CommentNotificationsState.Hidden, controller.state.value)
      assertNull(host.subscription, "the previous account's subscription must not keep delivering")
      assertFalse("unregisterWorker" in host.calls)
    }

    test("a browser failure is a sentence not a crash") {
      val host =
        CommentNotificationsControllerFakeHost().apply {
          subscribeFailure = "Registration failed - permission denied"
        }
      val controller = CommentNotificationsController(host)
      controller.load()
      host.permissionAnswer = PushPermission.Granted
      controller.toggle()
      val state = controller.state.value as CommentNotificationsState.Toggle
      assertFalse(state.on)
      assertTrue(state.message!!.contains("Registration failed"))
    }
  }

private class CommentNotificationsControllerFakeHost(
  override val environment: PushEnvironment = READY,
  var permission: PushPermission = PushPermission.Default,
  var subscription: PushSubscriptionInfo? = null,
) : CommentNotificationHost {
  val calls = mutableListOf<String>()
  val bodies = mutableMapOf<String, MutableList<String>>()
  var permissionRequests = 0
  var permissionAnswer = PushPermission.Default
  var subscribeFailure: String? = null
  private val responses =
    mutableMapOf(
      "GET /api/push/key" to PushHttpResponse(200, """{"publicKey":"$KEY","kinds":[]}"""),
      "GET /api/push/preferences" to
        PushHttpResponse(200, """{"kinds":["mentions","replies","reviews"],"devices":0}"""),
      "POST /api/push/subscribe" to
        PushHttpResponse(201, """{"kinds":["mentions","replies"],"devices":1}"""),
      "DELETE /api/push/subscribe" to PushHttpResponse(200, """{"kinds":[],"devices":0}"""),
    )

  fun respond(method: String, path: String, status: Int, body: String = "") {
    responses["$method $path"] = PushHttpResponse(status, body)
  }

  override fun permission(): PushPermission = permission

  override suspend fun requestPermission(): PushPermission {
    calls += "requestPermission"
    permissionRequests++
    permission = permissionAnswer
    return permissionAnswer
  }

  override suspend fun existingSubscription(): PushSubscriptionInfo? = subscription

  override suspend fun subscribe(publicKey: String): PushSubscriptionInfo {
    calls += "subscribe $publicKey"
    subscribeFailure?.let { error(it) }
    return (subscription ?: SUBSCRIPTION).also { subscription = it }
  }

  override suspend fun unsubscribe() {
    calls += "unsubscribe"
    subscription = null
  }

  override suspend fun unregisterWorker() {
    calls += "unregisterWorker"
  }

  override suspend fun request(method: String, path: String, body: String?): PushHttpResponse {
    calls += "$method $path"
    body?.let { bodies.getOrPut("$method $path") { mutableListOf() } += it }
    return responses["$method $path"] ?: PushHttpResponse(404)
  }
}

private const val KEY = "BPublicKeyBase64Url"

private val SUBSCRIPTION =
  PushSubscriptionInfo("https://fcm.googleapis.com/fcm/send/abc", "p256dh-key", "auth-secret")

private val READY =
  PushEnvironment(
    hostedByServer = true,
    isSecureContext = true,
    hasServiceWorker = true,
    hasPushManager = true,
    hasNotification = true,
    userAgent = "Mozilla/5.0 (X11; Linux x86_64) Chrome/130",
  )

private const val IPHONE_SAFARI =
  "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 Safari/604.1"

private const val IPAD_AS_MAC =
  "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 Safari/605.1.15"
