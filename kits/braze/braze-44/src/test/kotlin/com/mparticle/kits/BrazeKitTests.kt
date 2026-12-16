package com.mparticle.kits

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.util.SparseBooleanArray
import com.braze.Braze
import com.braze.enums.Month
import com.braze.enums.NotificationSubscriptionType
import com.braze.models.outgoing.BrazeProperties
import com.mparticle.MPEvent
import com.mparticle.MParticle
import com.mparticle.MParticle.IdentityType
import com.mparticle.MParticleOptions
import com.mparticle.commerce.CommerceEvent
import com.mparticle.commerce.Impression
import com.mparticle.commerce.Product
import com.mparticle.commerce.Promotion
import com.mparticle.commerce.TransactionAttributes
import com.mparticle.consent.ConsentState
import com.mparticle.consent.GDPRConsent
import com.mparticle.identity.IdentityApi
import com.mparticle.identity.MParticleUser
import com.mparticle.internal.ConfigManager
import com.mparticle.internal.ReportingManager
import com.mparticle.kits.mocks.MockBrazeKit
import com.mparticle.kits.mocks.MockContextApplication
import com.mparticle.kits.mocks.MockCoreCallbacks
import com.mparticle.kits.mocks.MockKitConfiguration
import com.mparticle.kits.mocks.MockKitManagerImpl
import com.mparticle.kits.mocks.MockSharedPreferences
import com.mparticle.kits.mocks.MockUser
import junit.framework.TestCase
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert
import org.junit.Before
import org.junit.Test
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.MockitoAnnotations
import java.lang.reflect.Method
import java.math.BigDecimal
import java.security.SecureRandom
import java.util.Calendar
import java.util.Locale

class BrazeKitTests {
    private var random = SecureRandom()

    private lateinit var braze: Braze.Companion

    @Mock
    private val mTypeFilters: SparseBooleanArray? = null

    @Mock
    lateinit var user: MParticleUser

    private val kit: BrazeKit
        get() = BrazeKit()

    @Before
    fun setup() {
        MockitoAnnotations.initMocks(this)
        Braze.clearPurchases()
        Braze.clearEvents()
        Braze.failCurrentUserLookup = false
        Braze.currentUser.userId = ""
        Braze.currentUser.customUserAttributes.clear()
        Braze.currentUser.customAttributeArray.clear()
        Braze.currentUser.dobYear = -1
        Braze.currentUser.dobMonth = null
        Braze.currentUser.dobDay = -1
        MParticle.setInstance(Mockito.mock(MParticle::class.java))
        Mockito.`when`(MParticle.getInstance()!!.Identity()).thenReturn(
            Mockito.mock(
                IdentityApi::class.java,
            ),
        )
        braze = Braze
    }

    @Test
    @Throws(Exception::class)
    fun testGetName() {
        val name = kit.name
        Assert.assertTrue(name.isNotEmpty())
    }

    /**
     * Kit *should* throw an exception when they're initialized with the wrong settings.
     */
    @Test
    @Throws(Exception::class)
    fun testOnKitCreate() {
        var e: Exception? = null
        try {
            val kit: KitIntegration = kit
            val settings = HashMap<String, String>()
            settings["fake setting"] = "fake"
            kit.onKitCreate(settings, MockContextApplication())
        } catch (ex: Exception) {
            e = ex
        }
        Assert.assertNotNull(e)
    }

    @Test
    @Throws(Exception::class)
    fun testClassName() {
        val options = Mockito.mock(MParticleOptions::class.java)
        val factory = KitIntegrationFactory(options)
        val integrations = factory.supportedKits.values
        // KitIntegrationFactory maps the Braze module id to the legacy AppboyKit FQCN.
        val className = AppboyKit::class.java.name
        for (integration in integrations) {
            if (integration.name == className) {
                return
            }
        }
        Assert.fail("$className not found as a known integration.")
    }

    private var hostName = "aRandomHost"

    @Test
    @Throws(Exception::class)
    fun testHostSetting() {
        val settings = HashMap<String, String>()
        settings[BrazeKit.HOST] = hostName
        settings[BrazeKit.APPBOY_KEY] = "key"
        val kit = MockBrazeKit()
        kit.onKitCreate(settings, MockContextApplication())
        Assert.assertTrue(kit.calledAuthority[0] == hostName)
    }

    @Test
    @Throws(Exception::class)
    fun testHostSettingNull() {
        // test that the key is set when it is passed in by the settings map
        val missingSettings = HashMap<String, String>()
        missingSettings[BrazeKit.APPBOY_KEY] = "key"
        val kit = MockBrazeKit()
        try {
            kit.onKitCreate(missingSettings, MockContextApplication())
        } catch (e: Exception) {
        }
        Assert.assertTrue(kit.calledAuthority[0] == null)
    }

    @Test
    @Throws(Exception::class)
    fun testHostSettingEmpty() {
        var nullSettings = HashMap<String, String?>()
        nullSettings[BrazeKit.HOST] = null
        nullSettings[BrazeKit.APPBOY_KEY] = "key"
        var kit = MockBrazeKit()
        try {
            kit.onKitCreate(nullSettings, MockContextApplication())
        } catch (e: Exception) {
        }
        Assert.assertTrue(kit.calledAuthority[0] == null)
        nullSettings = HashMap()
        nullSettings[BrazeKit.HOST] = ""
        nullSettings[BrazeKit.APPBOY_KEY] = "key"
        kit = MockBrazeKit()
        try {
            kit.onKitCreate(nullSettings, MockContextApplication())
        } catch (e: Exception) {
        }
        Assert.assertTrue(kit.calledAuthority[0] == null)
    }

    @Test
    fun testOnModify() {
        // make sure it doesn't crash if there is no email or customerId
        var e: Exception? = null
        try {
            BrazeKit().onModifyCompleted(MockUser(HashMap()), null)
        } catch (ex: Exception) {
            e = ex
        }
        Assert.assertNull(e)
        for (i in 0..3) {
            val values = arrayOfNulls<String>(2)
            val mockEmail = "mockEmail$i"
            val mockCustomerId = "12345$i"
            val kit: BrazeKit =
                object : BrazeKit() {
                    override fun setId(customerId: String) {
                        values[0] = customerId
                    }

                    override fun setEmail(email: String) {
                        if (values[0] == null) {
                            Assert.fail("customerId should have been set first")
                        }
                        values[1] = email
                    }
                }
            kit.identityType = IdentityType.CustomerId
            val map = HashMap<IdentityType, String>()
            map[IdentityType.Email] = mockEmail
            map[IdentityType.Alias] = "alias"
            map[IdentityType.Facebook] = "facebook"
            map[IdentityType.Facebook] = "fb"
            map[IdentityType.CustomerId] = mockCustomerId
            when (i) {
                0 -> {
                    kit.onModifyCompleted(MockUser(map), null)
                    kit.onIdentifyCompleted(MockUser(map), null)
                    kit.onLoginCompleted(MockUser(map), null)
                    kit.onLogoutCompleted(MockUser(map), null)
                }
                1 -> {
                    kit.onIdentifyCompleted(MockUser(map), null)
                    kit.onLoginCompleted(MockUser(map), null)
                    kit.onLogoutCompleted(MockUser(map), null)
                }
                2 -> {
                    kit.onLoginCompleted(MockUser(map), null)
                    kit.onLogoutCompleted(MockUser(map), null)
                }
                3 -> kit.onLogoutCompleted(MockUser(map), null)
            }
            Assert.assertEquals(mockCustomerId, values[0])
            Assert.assertEquals(mockEmail, values[1])
        }
    }

    @Test
    fun testOnKitCreateForwardsOnlyFilteredIdentities() {
        val rawUser = Mockito.mock(MParticleUser::class.java)
        val identities = HashMap<IdentityType, String>()
        identities[IdentityType.CustomerId] = "12345"
        identities[IdentityType.Email] = "mockEmail"
        Mockito.`when`(rawUser.userIdentities).thenReturn(identities)
        Mockito.`when`(MParticle.getInstance()!!.Identity().currentUser).thenReturn(rawUser)
        val values = arrayOfNulls<String>(2)
        val kit: BrazeKit =
            object : BrazeKit() {
                override fun setId(customerId: String) {
                    values[0] = customerId
                }

                override fun setEmail(email: String) {
                    values[1] = email
                }

                override fun queueDataFlush() {}
            }
        kit.kitManager =
            MockKitManagerImpl(
                Mockito.mock(Context::class.java),
                Mockito.mock(ReportingManager::class.java),
                MockCoreCallbacks(),
            )
        // a kit configuration whose identity filter excludes Email
        kit.configuration =
            object : KitConfiguration() {
                override fun getUserIdentityFilters(): SparseBooleanArray =
                    object : SparseBooleanArray() {
                        override fun size(): Int = 1

                        override fun get(
                            key: Int,
                            valueIfKeyNotFound: Boolean,
                        ): Boolean = key != IdentityType.Email.value
                    }
            }
        val settings = HashMap<String, String?>()
        settings[BrazeKit.APPBOY_KEY] = "key"
        settings[BrazeKit.USER_IDENTIFICATION_TYPE] = "CustomerId"

        kit.onKitCreate(settings, MockContextApplication())

        Assert.assertEquals("12345", values[0])
        Assert.assertNull("a filtered identity must not reach Braze", values[1])
    }

    @Test
    fun testAgeToDob() {
        val kit: BrazeKit = MockBrazeKit()
        val currentYear = Calendar.getInstance()[Calendar.YEAR]
        var calendar = kit.getCalendarMinusYears("5")
        calendar
            ?.get(Calendar.YEAR)
            ?.let { Assert.assertEquals((currentYear - 5).toLong(), it.toLong()) }
        calendar = kit.getCalendarMinusYears(22)
        calendar
            ?.get(Calendar.YEAR)
            ?.let { Assert.assertEquals((currentYear - 22).toLong(), it.toLong()) }

//        round down doubles
        calendar = kit.getCalendarMinusYears("5.001")
        calendar
            ?.get(Calendar.YEAR)
            ?.let { Assert.assertEquals((currentYear - 5).toLong(), it.toLong()) }
        calendar = kit.getCalendarMinusYears("5.9")
        calendar
            ?.get(Calendar.YEAR)
            ?.let { Assert.assertEquals((currentYear - 5).toLong(), it.toLong()) }

        // invalid ages (negative, non numeric), don't get set
        Assert.assertNull(kit.getCalendarMinusYears("asdv"))
        Assert.assertNull(kit.getCalendarMinusYears(-1))
    }

    @Test
    fun testSetSubscriptionGroupIds() {
        val settings = HashMap<String, String>()
        settings[BrazeKit.APPBOY_KEY] = "key"
        settings[BrazeKit.HOST] = hostName
        settings["subscriptionGroupMapping"] =
            "[{\"jsmap\":null,\"map\":\"test1\",\"maptype\":\"UserAttributeClass.Name\"," +
            "\"value\":\"00000000-0000-0000-0000-000000000000\"}," +
            "{\"jsmap\":null,\"map\":\"test2\",\"maptype\":\"UserAttributeClass.Name\"," +
            "\"value\":\"00000000-0000-0000-0000-000000000001\"}," +
            "{\"jsmap\":null,\"map\":\"test3\",\"maptype\":\"UserAttributeClass.Name\"," +
            "\"value\":\"00000000-0000-0000-0000-000000000002\"}]"
        val kit = MockBrazeKit()
        val currentUser = braze.currentUser

        kit.onKitCreate(settings, MockContextApplication())
        kit.onSetUserAttribute("test1", "true")
        kit.onSetUserAttribute("test2", "false")
        kit.onSetUserAttribute("test3", "notABoolean")
        Assert.assertEquals(2, currentUser.getCustomUserAttribute().size.toLong())
    }

//    @Test
//    fun testSetUserAttributeAge() {
//        val currentYear = Calendar.getInstance()[Calendar.YEAR]
//        val kit: BrazeKit = MockBrazeKit()
//        val currentUser = Braze.currentUser
//        Assert.assertEquals(-1, currentUser.dobDay.toLong())
//        Assert.assertEquals(-1, currentUser.dobYear.toLong())
//        Assert.assertNull(currentUser.dobMonth)
//        kit.setUserAttribute(MParticle.UserAttributes.AGE, "100")
//        Assert.assertEquals((currentYear - 100).toLong(), currentUser.dobYear.toLong())
//        Assert.assertEquals(1, currentUser.dobDay.toLong())
//        Assert.assertEquals(Month.JANUARY, currentUser.dobMonth)
//    }

//    @Test
//    fun testSetUserDoB() {
//        val kit = MockBrazeKit()
//        val currentUser = Braze.currentUser
//        val errorMessage = arrayOfNulls<String>(1)
//        Logger.setLogHandler(object : DefaultLogHandler() {
//            override fun log(priority: LogLevel, error: Throwable?, messages: String) {
//                if (priority == LogLevel.WARNING) {
//                    errorMessage[0] = messages
//                }
//            }
//        })
//
//        //valid
//        kit.setUserAttribute("dob", "1999-11-05")
//        Assert.assertEquals(1999, currentUser.dobYear.toLong())
//        Assert.assertEquals(5, currentUser.dobDay.toLong())
//        Assert.assertEquals(Month.NOVEMBER, currentUser.dobMonth)
//        Assert.assertNull(errorMessage[0])
//
//        //future
//        kit.setUserAttribute("dob", "2999-2-15")
//        Assert.assertEquals(2999, currentUser.dobYear.toLong())
//        Assert.assertEquals(15, currentUser.dobDay.toLong())
//        Assert.assertEquals(Month.FEBRUARY, currentUser.dobMonth)
//        Assert.assertNull(errorMessage[0])
//
//
//        //bad format (shouldn't crash, but should message)
//        var ex: Exception? = null
//        try {
//            kit.setUserAttribute("dob", "2kjb.21h045")
//            Assert.assertEquals(2999, currentUser.dobYear.toLong())
//            Assert.assertEquals(15, currentUser.dobDay.toLong())
//            Assert.assertEquals(Month.FEBRUARY, currentUser.dobMonth)
//            Assert.assertNotNull(errorMessage[0])
//        } catch (e: Exception) {
//            ex = e
//        }
//        Assert.assertNull(ex)
//    }

    @Test
    fun setIdentityType() {
        val possibleValues =
            arrayOf(
                "Other",
                "CustomerId",
                "Facebook",
                "Twitter",
                "Google",
                "Microsoft",
                "Yahoo",
                "Email",
                "Alias",
            )
        val mpid = "MPID"
        for (`val` in possibleValues) {
            val kit = kit
            val settings = HashMap<String, String>()
            settings[BrazeKit.USER_IDENTIFICATION_TYPE] = `val`
            kit.setIdentityType(settings)
            Assert.assertNotNull(kit.identityType)
            Assert.assertEquals(
                `val`.lowercase(Locale.getDefault()),
                kit.identityType?.name?.lowercase(Locale.getDefault()),
            )
            Assert.assertFalse(kit.isMpidIdentityType)
        }
        val settings = HashMap<String, String>()
        settings[BrazeKit.USER_IDENTIFICATION_TYPE] = mpid
        val kit = kit
        kit.setIdentityType(settings)
        Assert.assertNull(kit.identityType)
        Assert.assertTrue(kit.isMpidIdentityType)
    }

    @Test
    fun setId() {
        val userIdentities = HashMap<IdentityType, String>()
        val user = Mockito.mock(MParticleUser::class.java)
        Mockito.`when`(user.userIdentities).thenReturn(userIdentities)
        val mockId = random.nextLong()
        Mockito.`when`(user.id).thenReturn(mockId)
        Assert.assertEquals(mockId.toString(), kit.getIdentity(true, null, user))
        for (identityType in IdentityType.values()) {
            val identityValue = random.nextLong().toString()
            userIdentities[identityType] = identityValue
            Assert.assertEquals(identityValue, kit.getIdentity(false, identityType, user))
        }
        Assert.assertNull(kit.getIdentity(false, null, null))
    }

//    @Test
//    fun addRemoveAttributeFromEventTest() {
//        val kit = MockBrazeKit()
//        val currentUser = Braze.currentUser
//        kit.configuration = object : MockKitConfiguration() {
//
//            override fun getEventAttributesAddToUser(): Map<Int, String> {
//                val map = HashMap<Int, String>()
//                map[KitUtils.hashForFiltering(
//                    MParticle.EventType.Navigation.toString() + "Navigation Event" + "key1"
//                )] = "output"
//                return map
//            }
//
//            override fun getEventAttributesRemoveFromUser(): Map<Int, String> {
//                val map = HashMap<Int, String>()
//                map[KitUtils.hashForFiltering(
//                    MParticle.EventType.Location.toString() + "location event" + "key1"
//                )] = "output"
//                return map
//            }
//
//        }
//        val customAttributes = HashMap<String, String>()
//        customAttributes["key1"] = "value1"
//        kit.logEvent(
//            MPEvent.Builder("Navigation Event", MParticle.EventType.Navigation)
//                .customAttributes(customAttributes)
//                .build()
//        )
//        var attributes = currentUser.customAttributeArray["output"]
//        if (attributes != null) {
//            Assert.assertEquals(1, attributes.size)
//            Assert.assertEquals("value1", attributes[0])
//        }
//        kit.logEvent(
//            MPEvent.Builder("location event", MParticle.EventType.Location)
//                .customAttributes(customAttributes)
//                .build()
//        )
//        attributes = currentUser.customAttributeArray["output"]
//
//        if (attributes != null) {
//            Assert.assertEquals(0, attributes.size)
//        }
//    }

    @Test
    fun testPurchaseCurrency() {
        val kit = MockBrazeKit()
        val product =
            Product
                .Builder("product name", "sku1", 4.5)
                .build()
        val commerceEvent =
            CommerceEvent
                .Builder(Product.CHECKOUT, product)
                .currency("Moon Dollars")
                .build()
        kit.logTransaction(commerceEvent, product)
        val braze = Braze
        val purchases = braze.purchases
        Assert.assertEquals(1, purchases.size.toLong())
        val purchase = purchases[0]
        Assert.assertEquals("Moon Dollars", purchase.currency)
        Assert.assertNull(
            purchase.purchaseProperties.properties[CommerceEventUtils.Constants.ATT_ACTION_CURRENCY_CODE],
        )
    }

    @Test
    fun testPurchaseDefaultCurrency() {
        val kit = MockBrazeKit()
        val product =
            Product
                .Builder("product name", "sku1", 4.5)
                .build()
        val commerceEvent =
            CommerceEvent
                .Builder(Product.CHECKOUT, product)
                .build()
        kit.logTransaction(commerceEvent, product)
        val braze = Braze
        val purchases = braze.purchases
        Assert.assertEquals(1, purchases.size.toLong())
        val purchase = purchases[0]
        Assert.assertEquals(CommerceEventUtils.Constants.DEFAULT_CURRENCY_CODE, purchase.currency)
        Assert.assertNull(
            purchase.purchaseProperties.properties[CommerceEventUtils.Constants.ATT_ACTION_CURRENCY_CODE],
        )
    }

    @Test
    fun testPurchase() {
        val kit = MockBrazeKit()
        val customAttributes = HashMap<String, String>()
        customAttributes["key1"] = "value1"
        customAttributes["key #2"] = "value #3"
        val productCustomAttributes = HashMap<String, String>()
        productCustomAttributes["productKey1"] = "value1"
        productCustomAttributes["productKey2"] = "value2"
        val transactionAttributes =
            TransactionAttributes("the id")
                .setTax(100.0)
                .setShipping(12.0)
                .setRevenue(99.0)
                .setCouponCode("coupon code")
                .setAffiliation("the affiliation")
        val product =
            Product
                .Builder("product name", "sku1", 4.5)
                .quantity(5.0)
                .brand("testBrand")
                .variant("testVariant")
                .position(1)
                .category("testCategory")
                .customAttributes(productCustomAttributes)
                .build()
        val commerceEvent =
            CommerceEvent
                .Builder(Product.PURCHASE, product)
                .currency("Moon Dollars")
                .productListName("product list name")
                .productListSource("the source")
                .customAttributes(customAttributes)
                .transactionAttributes(transactionAttributes)
                .build()
        kit.logTransaction(commerceEvent, product)
        val braze = Braze
        val purchases = braze.purchases
        Assert.assertEquals(1, purchases.size.toLong())
        val purchase = purchases[0]
        Assert.assertEquals("Moon Dollars", purchase.currency)
        Assert.assertEquals(5.0, purchase.quantity.toDouble(), 0.01)
        Assert.assertEquals("sku1", purchase.sku)
        Assert.assertEquals(BigDecimal(4.5), purchase.unitPrice)
        Assert.assertNotNull(purchase.purchaseProperties)
        val properties = purchase.purchaseProperties.properties
        Assert.assertEquals(properties.remove(CommerceEventUtils.Constants.ATT_SHIPPING), 12.0)
        Assert.assertEquals(
            properties.remove(CommerceEventUtils.Constants.ATT_ACTION_PRODUCT_LIST_SOURCE),
            "the source",
        )
        Assert.assertEquals(properties.remove(CommerceEventUtils.Constants.ATT_TAX), 100.0)
        Assert.assertEquals(properties.remove(CommerceEventUtils.Constants.ATT_TOTAL), 99.0)
        Assert.assertEquals(
            properties.remove(CommerceEventUtils.Constants.ATT_ACTION_PRODUCT_ACTION_LIST),
            "product list name",
        )
        Assert.assertEquals(
            properties.remove(CommerceEventUtils.Constants.ATT_PRODUCT_COUPON_CODE),
            "coupon code",
        )
        Assert.assertEquals(
            properties.remove(CommerceEventUtils.Constants.ATT_TRANSACTION_ID),
            "the id",
        )
        Assert.assertEquals(
            properties.remove(CommerceEventUtils.Constants.ATT_AFFILIATION),
            "the affiliation",
        )
        Assert.assertEquals(
            properties.remove(CommerceEventUtils.Constants.ATT_PRODUCT_NAME),
            "product name",
        )
        Assert.assertEquals(
            properties.remove(CommerceEventUtils.Constants.ATT_PRODUCT_CATEGORY),
            "testCategory",
        )
        Assert.assertEquals(
            properties.remove(CommerceEventUtils.Constants.ATT_PRODUCT_BRAND),
            "testBrand",
        )
        Assert.assertEquals(
            properties.remove(CommerceEventUtils.Constants.ATT_PRODUCT_POSITION),
            1,
        )
        Assert.assertEquals(
            properties.remove(CommerceEventUtils.Constants.ATT_PRODUCT_VARIANT),
            "testVariant",
        )

        // Custom Attributes
        Assert.assertEquals(properties.remove("key1"), "value1")
        Assert.assertEquals(properties.remove("key #2"), "value #3")

        // Product Custom Attributes
        Assert.assertEquals(properties.remove("productKey1"), "value1")
        Assert.assertEquals(properties.remove("productKey2"), "value2")

        val emptyAttributes = HashMap<String, String>()
        Assert.assertEquals(emptyAttributes, properties)
    }

    @Test
    fun testEnhancedPurchase() {
        val emptyAttributes = HashMap<String, String>()
        val kit = MockBrazeKit()
        val customAttributes = HashMap<String, String>()
        customAttributes["key1"] = "value1"
        customAttributes["key #2"] = "value #3"
        val transactionAttributes =
            TransactionAttributes("the id")
                .setTax(100.0)
                .setShipping(12.0)
                .setRevenue(99.0)
                .setCouponCode("coupon code")
                .setAffiliation("the affiliation")
        val product =
            Product
                .Builder("product name", "sku1", 4.5)
                .quantity(5.0)
                .build()
        val commerceEvent =
            CommerceEvent
                .Builder(Product.PURCHASE, product)
                .currency("Moon Dollars")
                .productListName("product list name")
                .productListSource("the source")
                .customAttributes(customAttributes)
                .transactionAttributes(transactionAttributes)
                .build()
        kit.logOrderLevelTransaction(commerceEvent)
        val braze = Braze
        val purchases = braze.purchases
        Assert.assertEquals(1, purchases.size.toLong())
        val purchase = purchases[0]
        Assert.assertEquals("Moon Dollars", purchase.currency)
        Assert.assertEquals(1.0, purchase.quantity.toDouble(), 0.01)
        Assert.assertEquals("eCommerce - purchase", purchase.sku)
        Assert.assertEquals(BigDecimal(99.0), purchase.unitPrice)
        Assert.assertNotNull(purchase.purchaseProperties)
        val properties = purchase.purchaseProperties.properties
        val productArray = properties.remove(BrazeKit.PRODUCT_KEY)
        Assert.assertTrue(productArray is JSONArray)
        val jsonArray = productArray as JSONArray
        Assert.assertEquals(1, jsonArray.length())
        val productJson = jsonArray.getJSONObject(0)
        Assert.assertEquals(
            22.5,
            productJson.getDouble(CommerceEventUtils.Constants.ATT_PRODUCT_TOTAL_AMOUNT),
            0.001,
        )
        Assert.assertEquals(
            4.5,
            productJson.getDouble(CommerceEventUtils.Constants.ATT_PRODUCT_PRICE),
            0.001,
        )
        Assert.assertEquals(
            5.0,
            productJson.getDouble(CommerceEventUtils.Constants.ATT_PRODUCT_QUANTITY),
            0.001,
        )
        Assert.assertEquals(
            "sku1",
            productJson.getString(CommerceEventUtils.Constants.ATT_PRODUCT_ID),
        )
        Assert.assertEquals(
            "product name",
            productJson.getString(CommerceEventUtils.Constants.ATT_PRODUCT_NAME),
        )
        Assert.assertEquals(5, productJson.length())
        Assert.assertEquals(properties.remove(CommerceEventUtils.Constants.ATT_SHIPPING), 12.0)
        Assert.assertEquals(properties.remove(CommerceEventUtils.Constants.ATT_TAX), 100.0)
        Assert.assertEquals(
            properties.remove(CommerceEventUtils.Constants.ATT_PRODUCT_COUPON_CODE),
            "coupon code",
        )
        Assert.assertEquals(
            properties.remove(CommerceEventUtils.Constants.ATT_AFFILIATION),
            "the affiliation",
        )
        Assert.assertEquals(
            properties.remove(CommerceEventUtils.Constants.ATT_ACTION_PRODUCT_LIST_SOURCE),
            "the source",
        )
        Assert.assertEquals(properties.remove(CommerceEventUtils.Constants.ATT_TOTAL), 99.0)
        Assert.assertEquals(
            properties.remove(CommerceEventUtils.Constants.ATT_ACTION_PRODUCT_ACTION_LIST),
            "product list name",
        )
        Assert.assertEquals(
            properties.remove(CommerceEventUtils.Constants.ATT_TRANSACTION_ID),
            "the id",
        )

        val brazeCustomAttributesDictionary = properties.remove(BrazeKit.CUSTOM_ATTRIBUTES_KEY)
        if (brazeCustomAttributesDictionary is BrazeProperties) {
            val customAttributesDictionary = brazeCustomAttributesDictionary.properties
            Assert.assertEquals(customAttributesDictionary.remove("key1"), "value1")
            Assert.assertEquals(customAttributesDictionary.remove("key #2"), "value #3")
            Assert.assertEquals(emptyAttributes, customAttributesDictionary)
        }
        Assert.assertEquals(emptyAttributes, properties)
    }

//    @Test
//    fun testPromotion() {
//        val emptyAttributes = HashMap<String, String>()
//        val kit = MockBrazeKit()
//        kit.configuration = MockKitConfiguration()
//        val customAttributes = HashMap<String, String>()
//        customAttributes["key1"] = "value1"
//        customAttributes["key #2"] = "value #3"
//        val promotion = Promotion().apply {
//            id = "my_promo_1"
//            creative = "sale_banner_1"
//            name = "App-wide 50% off sale"
//            position ="dashboard_bottom"
//        }
//        val commerceEvent = CommerceEvent.Builder(Promotion.VIEW, promotion)
//            .customAttributes(customAttributes)
//            .build()
//        kit.logEvent(commerceEvent)
//
//        val braze = Braze
//        val events = braze.events
//        Assert.assertEquals(1, events.size.toLong())
//        val event = events.values.iterator().next()
//        Assert.assertNotNull(event.properties)
//        val properties = event.properties
//
//        Assert.assertEquals(properties.remove("Id"), "my_promo_1")
//        Assert.assertEquals(properties.remove("Name"), "App-wide 50% off sale")
//        Assert.assertEquals(properties.remove("Position"), "dashboard_bottom")
//        Assert.assertEquals(properties.remove("Creative"), "sale_banner_1")
//        Assert.assertEquals(properties.remove("key1"), "value1")
//        Assert.assertEquals(properties.remove("key #2"), "value #3")
//
//        Assert.assertEquals(emptyAttributes, properties)
//    }

    @Test
    fun testEnhancedPromotion() {
        val emptyAttributes = HashMap<String, String>()
        val kit = MockBrazeKit()
        kit.configuration = MockKitConfiguration()
        val customAttributes = HashMap<String, String>()
        customAttributes["key1"] = "value1"
        customAttributes["key #2"] = "value #3"
        val promotion =
            Promotion().apply {
                id = "my_promo_1"
                creative = "sale_banner_1"
                name = "App-wide 50% off sale"
                position = "dashboard_bottom"
            }
        val commerceEvent =
            CommerceEvent
                .Builder(Promotion.VIEW, promotion)
                .customAttributes(customAttributes)
                .build()
        kit.logOrderLevelTransaction(commerceEvent)
        val braze = Braze
        val events = braze.events
        Assert.assertEquals(1, events.size.toLong())
        val event = events.values.iterator().next()
        Assert.assertNotNull(event.properties)
        val properties = event.properties

        val promotionArray = properties.remove(BrazeKit.PROMOTION_KEY)
        Assert.assertTrue(promotionArray is JSONArray)
        if (promotionArray is Array<*>) {
            Assert.assertEquals(1, promotionArray.size.toLong())
            val promotionBrazeProperties = promotionArray[0]
            if (promotionBrazeProperties is BrazeProperties) {
                val promotionProperties = promotionBrazeProperties.properties
                Assert.assertEquals(
                    promotionProperties.remove(CommerceEventUtils.Constants.ATT_PROMOTION_ID),
                    "my_promo_1",
                )
                Assert.assertEquals(
                    promotionProperties.remove(CommerceEventUtils.Constants.ATT_PROMOTION_NAME),
                    "App-wide 50% off sale",
                )
                Assert.assertEquals(
                    promotionProperties.remove(CommerceEventUtils.Constants.ATT_PROMOTION_POSITION),
                    "dashboard_bottom",
                )
                Assert.assertEquals(
                    promotionProperties.remove(CommerceEventUtils.Constants.ATT_PROMOTION_CREATIVE),
                    "sale_banner_1",
                )
                Assert.assertEquals(emptyAttributes, promotionProperties)
            }
        }

        val brazeCustomAttributesDictionary = properties.remove(BrazeKit.CUSTOM_ATTRIBUTES_KEY)
        if (brazeCustomAttributesDictionary is BrazeProperties) {
            val customAttributesDictionary = brazeCustomAttributesDictionary.properties
            Assert.assertEquals(customAttributesDictionary.remove("key1"), "value1")
            Assert.assertEquals(customAttributesDictionary.remove("key #2"), "value #3")
            Assert.assertEquals(emptyAttributes, customAttributesDictionary)
        }

        Assert.assertEquals(properties.remove(CommerceEventUtils.Constants.ATT_TOTAL), 0.0)

        Assert.assertEquals(emptyAttributes, properties)
    }

//    @Test
//    fun testImpression() {
//        val kit = MockBrazeKit()
//        kit.configuration = MockKitConfiguration()
//        val customAttributes = HashMap<String, String>()
//        customAttributes["key1"] = "value1"
//        customAttributes["key #2"] = "value #3"
//        val product = Product.Builder("product name", "sku1", 4.5)
//            .quantity(5.0)
//            .build()
//        val impression = Impression("Suggested Products List", product).let {
//            CommerceEvent.Builder(it).build()
//        }
//        val commerceEvent = CommerceEvent.Builder(impression)
//            .customAttributes(customAttributes)
//            .build()
//
//        kit.logEvent(commerceEvent)
//
//        val braze = Braze
//        val events = braze.events
//        Assert.assertEquals(1, events.size.toLong())
//        val event = events.values.iterator().next()
//        Assert.assertNotNull(event.properties)
//        val properties = event.properties
//
//        Assert.assertEquals(
//            properties.remove(CommerceEventUtils.Constants.ATT_PRODUCT_TOTAL_AMOUNT), "22.5"
//        )
//        Assert.assertEquals(
//            properties.remove(CommerceEventUtils.Constants.ATT_PRODUCT_NAME), "product name"
//        )
//        Assert.assertEquals(
//            properties.remove(CommerceEventUtils.Constants.ATT_PRODUCT_QUANTITY), "5.0"
//        )
//        Assert.assertEquals(properties.remove(CommerceEventUtils.Constants.ATT_PRODUCT_ID), "sku1")
//        Assert.assertEquals(
//            properties.remove(CommerceEventUtils.Constants.ATT_PRODUCT_PRICE), "4.5"
//        )
//        Assert.assertEquals(
//            properties.remove("Product Impression List"), "Suggested Products List"
//        )
//        Assert.assertEquals(properties.remove("key1"), "value1")
//        Assert.assertEquals(properties.remove("key #2"), "value #3")
//
//        val emptyAttributes = HashMap<String, String>()
//        Assert.assertEquals(emptyAttributes, properties)
//    }

    @Test
    fun testEnhancedImpression() {
        val emptyAttributes = HashMap<String, String>()
        val kit = MockBrazeKit()
        kit.configuration = MockKitConfiguration()
        val customAttributes = HashMap<String, String>()
        customAttributes["key1"] = "value1"
        customAttributes["key #2"] = "value #3"
        val product =
            Product
                .Builder("product name", "sku1", 4.5)
                .quantity(5.0)
                .customAttributes(customAttributes)
                .build()
        val impression =
            Impression("Suggested Products List", product).let {
                CommerceEvent.Builder(it).build()
            }
        val commerceEvent =
            CommerceEvent
                .Builder(impression)
                .customAttributes(customAttributes)
                .build()
        kit.logOrderLevelTransaction(commerceEvent)
        val braze = Braze
        val events = braze.events
        Assert.assertEquals(1, events.size.toLong())
        val event = events.values.iterator().next()
        Assert.assertNotNull(event.properties)
        val properties = event.properties

        val impressionArray = properties.remove(BrazeKit.IMPRESSION_KEY)
        Assert.assertTrue(impressionArray is JSONArray)
        if (impressionArray is Array<*>) {
            Assert.assertEquals(1, impressionArray.size.toLong())
            val impressionBrazeProperties = impressionArray[0]
            if (impressionBrazeProperties is BrazeProperties) {
                val impressionProperties = impressionBrazeProperties.properties
                Assert.assertEquals(
                    impressionProperties.remove("Product Impression List"),
                    "Suggested Products List",
                )
                val productArray = impressionProperties.remove(BrazeKit.PRODUCT_KEY)
                Assert.assertTrue(productArray is Array<*>)
                if (productArray is Array<*>) {
                    Assert.assertEquals(1, productArray.size.toLong())
                    val productBrazeProperties = productArray[0]
                    if (productBrazeProperties is BrazeProperties) {
                        val productProperties = productBrazeProperties.properties
                        Assert.assertEquals(
                            productProperties.remove(
                                CommerceEventUtils.Constants.ATT_PRODUCT_TOTAL_AMOUNT,
                            ),
                            22.5,
                        )
                        Assert.assertEquals(
                            productProperties.remove(CommerceEventUtils.Constants.ATT_PRODUCT_NAME),
                            "product name",
                        )
                        Assert.assertEquals(
                            productProperties.remove(
                                CommerceEventUtils.Constants.ATT_PRODUCT_QUANTITY,
                            ),
                            5.0,
                        )
                        Assert.assertEquals(
                            productProperties.remove(CommerceEventUtils.Constants.ATT_PRODUCT_ID),
                            "sku1",
                        )
                        Assert.assertEquals(
                            productProperties.remove(
                                CommerceEventUtils.Constants.ATT_PRODUCT_PRICE,
                            ),
                            4.5,
                        )
                        val brazeProductCustomAttributesDictionary =
                            productProperties.remove(BrazeKit.CUSTOM_ATTRIBUTES_KEY)
                        if (brazeProductCustomAttributesDictionary is BrazeProperties) {
                            val customProductAttributesDictionary =
                                brazeProductCustomAttributesDictionary.properties
                            Assert.assertEquals(
                                customProductAttributesDictionary.remove("key1"),
                                "value1",
                            )
                            Assert.assertEquals(
                                customProductAttributesDictionary.remove("key #2"),
                                "value #3",
                            )
                            Assert.assertEquals(emptyAttributes, customProductAttributesDictionary)
                        }
                        Assert.assertEquals(emptyAttributes, productProperties)
                    }
                    Assert.assertEquals(emptyAttributes, impressionProperties)
                }
            }
        }

        val brazeCustomAttributesDictionary = properties.remove(BrazeKit.CUSTOM_ATTRIBUTES_KEY)
        if (brazeCustomAttributesDictionary is BrazeProperties) {
            val customAttributesDictionary = brazeCustomAttributesDictionary.properties
            Assert.assertEquals(customAttributesDictionary.remove("key1"), "value1")
            Assert.assertEquals(customAttributesDictionary.remove("key #2"), "value #3")
            Assert.assertEquals(emptyAttributes, customAttributesDictionary)
        }

        Assert.assertEquals(properties.remove(CommerceEventUtils.Constants.ATT_TOTAL), 0.0)

        Assert.assertEquals(emptyAttributes, properties)
    }

//    @Test
//    fun setUserAttributeTyped() {
//        val kit = MockBrazeKit()
//        kit.enableTypeDetection = true
//        val currentUser = Braze.currentUser
//        kit.setUserAttribute("foo", "true")
//        Assert.assertTrue(currentUser.customUserAttributes["foo"] is Boolean)
//        Assert.assertEquals(currentUser.customUserAttributes["foo"], true)
//        kit.setUserAttribute("foo", "1")
//        Assert.assertTrue(currentUser.customUserAttributes["foo"] is Int)
//        Assert.assertEquals(currentUser.customUserAttributes["foo"], 1)
//        kit.setUserAttribute("foo", "1.1")
//        Assert.assertTrue(currentUser.customUserAttributes["foo"] is Double)
//        Assert.assertEquals(currentUser.customUserAttributes["foo"], 1.1)
//        kit.setUserAttribute("foo", "bar")
//        Assert.assertTrue(currentUser.customUserAttributes["foo"] is String)
//        Assert.assertEquals(currentUser.customUserAttributes["foo"], "bar")
//    }

//    @Test
//    fun testEventStringType() {
//        val kit = MockBrazeKit()
//        kit.configuration = MockKitConfiguration()
//        val customAttributes = HashMap<String, String?>()
//        customAttributes["foo"] = "false"
//        customAttributes["bar"] = "1"
//        customAttributes["baz"] = "1.5"
//        customAttributes["fuzz?"] = "foobar"
//        val customEvent = MPEvent.Builder("testEvent", MParticle.EventType.Location)
//            .customAttributes(customAttributes)
//            .build()
//        kit.enableTypeDetection = true
//        kit.logEvent(customEvent)
//        val braze = Braze
//        val events = braze.events
//        Assert.assertEquals(1, events.values.size.toLong())
//        val event = events.values.iterator().next()
//        val properties = event.properties
//        Assert.assertEquals(properties.remove("foo"), false)
//        Assert.assertEquals(properties.remove("bar"), 1)
//        Assert.assertEquals(properties.remove("baz"), 1.5)
//        Assert.assertEquals(properties.remove("fuzz?"), "foobar")
//        Assert.assertEquals(0, properties.size.toLong())
//    }

//    @Test
//    fun testLogCommerceEvent() {
//        val kit = MockBrazeKit()
//
//        val product: Product = Product.Builder("La Enchilada", "13061043670", 12.5)
//            .quantity(1.0)
//            .build()
//
//        val txAttributes = TransactionAttributes()
//            .setRevenue(product.getTotalAmount())
//
//        kit.configuration = MockKitConfiguration()
//        val customAttributes: MutableMap<String, String> = HashMap()
//        customAttributes["currentLocationLongitude"] = "2.1811267"
//        customAttributes["country"] = "ES"
//        customAttributes["deliveryLocationLatitude"] = "41.4035798"
//        customAttributes["appVersion"] = "5.201.0"
//        customAttributes["city"] = "BCN"
//        customAttributes["deviceId"] = "1104442582"
//        customAttributes["platform"] = "android"
//        customAttributes["isAuthorized"] = "true"
//        customAttributes["productSelectionOrigin"] = "Catalogue"
//        customAttributes["currentLocationLatitude"] = "41.4035798"
//        customAttributes["collectionId"] = "1180889389"
//        customAttributes["multiplatformVersion"] = "1.0.288"
//        customAttributes["deliveryLocationTimestamp"] = "1675344636685"
//        customAttributes["productId"] = "13061043670"
//        customAttributes["storeAddressId"] = "300482"
//        customAttributes["currentLocationAccuracy"] = "19.278"
//        customAttributes["productAddedOrigin"] = "Item Detail Add to Order"
//        customAttributes["deliveryLocationLongitude"] = "2.1811267"
//        customAttributes["currentLocationTimestamp"] = "1675344636685"
//        customAttributes["dynamicSessionId"] = "67f8fb8d-8d14-4f0e-bf1a-73fb8e6eed95"
//        customAttributes["deliveryLocationAccuracy"] = "19.278"
//        customAttributes["categoryId"] = "1"
//        customAttributes["isSponsored"] = "false"
//
//        val commerceEvent: CommerceEvent = CommerceEvent.Builder(Product.ADD_TO_CART, product)
//            .currency("EUR")
//            .customAttributes(customAttributes)
//            .transactionAttributes(txAttributes)
//            .build()
//        kit.logEvent(commerceEvent)
//
//        val braze = Braze
//        val events = braze.events
//        Assert.assertEquals(1, events.size.toLong())
//        val event = events.values.iterator().next()
//        Assert.assertNotNull(event.properties)
//        val properties = event.properties
//
//        Assert.assertEquals(properties.remove("Name"), "La Enchilada")
//        Assert.assertEquals(properties.remove("Total Product Amount"), "12.5")
//        Assert.assertEquals(properties.remove("Id"), "13061043670")
//        for (item in customAttributes) {
//            Assert.assertTrue(properties.containsKey(item.key))
//            Assert.assertTrue(properties.containsValue(item.value))
//        }
//    }

//    @Test
//    fun testEventStringTypeNotEnabled() {
//        val kit = MockBrazeKit()
//        kit.configuration = MockKitConfiguration()
//        val customAttributes = HashMap<String, String?>()
//        customAttributes["foo"] = "false"
//        customAttributes["bar"] = "1"
//        customAttributes["baz"] = "1.5"
//        customAttributes["fuzz?"] = "foobar"
//        val customEvent = MPEvent.Builder("testEvent", MParticle.EventType.Location)
//            .customAttributes(customAttributes)
//            .build()
//        kit.enableTypeDetection = false
//        kit.logEvent(customEvent)
//        val braze = Braze
//        val events = braze.events
//        Assert.assertEquals(1, events.values.size.toLong())
//        val event = events.values.iterator().next()
//        val properties = event.properties
//        Assert.assertEquals(properties.remove("foo"), "false")
//        Assert.assertEquals(properties.remove("bar"), "1")
//        Assert.assertEquals(properties.remove("baz"), "1.5")
//        Assert.assertEquals(properties.remove("fuzz?"), "foobar")
//        Assert.assertEquals(0, properties.size.toLong())
//    }

    @Test
    fun testCustomAttributes_log_add_attribute_event() {
        val kit = MockBrazeKit()
        val currentUser = braze.currentUser

        kit.configuration = MockKitConfiguration()

        val jsonObject = JSONObject()
        val mapValue = JSONObject()
        // this is hash for event attribute i.e combination of eventType + eventName + attribute key
        mapValue.put("888169310", "testEvent")
        val eaaObject = JSONObject()
        eaaObject.put("eaa", mapValue)
        jsonObject.put("hs", eaaObject)

        Mockito.`when`(mTypeFilters!!.size()).thenReturn(0)

        var kitConfiguration = MockKitConfiguration.createKitConfiguration(jsonObject)
        kit.configuration = kitConfiguration
        val customAttributes: MutableMap<String, String> = HashMap()
        customAttributes["destination"] = "Shop"
        val event =
            MPEvent
                .Builder("AndroidTEST", MParticle.EventType.Navigation)
                .customAttributes(customAttributes)
                .build()
        val instance = MParticle.getInstance()
        instance?.logEvent(event)
        kit.logEvent(event)
        Assert.assertEquals(1, braze.events.size.toLong())
        Assert.assertEquals(1, currentUser.getCustomAttribute().size.toLong())
        var outputKey = ""
        for (keys in currentUser.getCustomAttribute().keys) {
            outputKey = keys
            break
        }
        Assert.assertEquals("testEvent", outputKey)
    }

    @Test
    fun testCustomAttributes_log_remove_attribute_event() {
        val kit = MockBrazeKit()
        val currentUser = braze.currentUser

        kit.configuration = MockKitConfiguration()

        val jsonObject = JSONObject()
        val mapValue = JSONObject()
        // this is hash for event attribute i.e combination of eventType + eventName + attribute key
        mapValue.put("888169310", "testEvent")
        val eaaObject = JSONObject()
        eaaObject.put("eaa", mapValue)
        eaaObject.put("ear", mapValue)
        jsonObject.put("hs", eaaObject)

        Mockito.`when`(mTypeFilters!!.size()).thenReturn(0)

        var kitConfiguration = MockKitConfiguration.createKitConfiguration(jsonObject)
        kit.configuration = kitConfiguration
        val customAttributes: MutableMap<String, String> = HashMap()
        customAttributes["destination"] = "Shop"
        val event =
            MPEvent
                .Builder("AndroidTEST", MParticle.EventType.Navigation)
                .customAttributes(customAttributes)
                .build()
        val instance = MParticle.getInstance()
        instance?.logEvent(event)
        kit.logEvent(event)
        Assert.assertEquals(1, braze.events.size.toLong())
        Assert.assertEquals(0, currentUser.getCustomAttribute().size.toLong())
    }

    @Test
    fun testCustomAttributes_log_add_customUserAttribute_event() {
        val kit = MockBrazeKit()
        val currentUser = braze.currentUser

        kit.configuration = MockKitConfiguration()

        val jsonObject = JSONObject()
        val mapValue = JSONObject()
        // this is hash for event attribute i.e combination of eventType + eventName + attribute key
        mapValue.put("888169310", "testEvent")
        val eaaObject = JSONObject()
        eaaObject.put("eas", mapValue)
        jsonObject.put("hs", eaaObject)

        Mockito.`when`(mTypeFilters!!.size()).thenReturn(0)

        var kitConfiguration = MockKitConfiguration.createKitConfiguration(jsonObject)
        kit.configuration = kitConfiguration
        val customAttributes: MutableMap<String, String> = HashMap()
        customAttributes["destination"] = "Shop"
        val event =
            MPEvent
                .Builder("AndroidTEST", MParticle.EventType.Navigation)
                .customAttributes(customAttributes)
                .build()
        val instance = MParticle.getInstance()
        instance?.logEvent(event)
        kit.logEvent(event)
        Assert.assertEquals(1, braze.events.size.toLong())
        Assert.assertEquals(1, currentUser.getCustomUserAttribute().size.toLong())
        var outputKey = ""
        for (keys in currentUser.getCustomUserAttribute().keys) {
            outputKey = keys
            break
        }
        Assert.assertEquals("testEvent", outputKey)
    }

    @Test
    fun testParseToNestedMap_When_JSON_Is_INVALID() {
        val kit = MockBrazeKit()
        var jsonInput =
            "{'GDPR':{'marketing':'{:false,'timestamp':1711038269644:'Test consent'," +
                "'location':'17 Cherry Tree Lane','hardware_id':'IDFA:a5d934n0-232f-4afc-2e9a-3832d95zc702'}," +
                "'performance':'{'consented':true,'timestamp':1711038269644," +
                "'document':'parental_consent_agreement_v2','location':'17 Cherry Tree Lan 3'," +
                "'hardware_id':'IDFA:a5d934n0-232f-4afc-2e9a-3832d95zc702'}'}," +
                "'CCPA':'{'consented':true,'timestamp':1711038269644," +
                "'document':'ccpa_consent_agreement_v3','location':'17 Cherry Tree Lane'," +
                "'hardware_id':'IDFA:a5d934n0-232f-4afc-2e9a-3832d95zc702'}'}"

        val method: Method =
            BrazeKit::class.java.getDeclaredMethod(
                "parseToNestedMap",
                String::class.java,
            )
        method.isAccessible = true
        val result = method.invoke(kit, jsonInput)
        Assert.assertEquals(mutableMapOf<String, Any>(), result)
    }

    @Test
    fun testParseToNestedMap_When_JSON_Is_Empty() {
        val kit = MockBrazeKit()
        var jsonInput = ""

        val method: Method =
            BrazeKit::class.java.getDeclaredMethod(
                "parseToNestedMap",
                String::class.java,
            )
        method.isAccessible = true
        val result = method.invoke(kit, jsonInput)
        Assert.assertEquals(mutableMapOf<String, Any>(), result)
    }

    @Test
    fun testSearchKeyInNestedMap_When_Input_Key_Is_Empty_String() {
        val kit = MockBrazeKit()
        val map =
            mapOf(
                "FeatureEnabled" to true,
                "settings" to
                    mapOf(
                        "darkMode" to false,
                        "notifications" to
                            mapOf(
                                "email" to false,
                                "push" to true,
                                "lastUpdated" to 1633046400000L,
                            ),
                    ),
            )
        val method: Method =
            BrazeKit::class.java.getDeclaredMethod(
                "searchKeyInNestedMap",
                Map::class.java,
                Any::class.java,
            )
        method.isAccessible = true
        val result = method.invoke(kit, map, "")
        Assert.assertEquals(null, result)
    }

    @Test
    fun testSearchKeyInNestedMap_When_Input_Is_Empty_Map() {
        val kit = MockBrazeKit()
        val emptyMap: Map<String, Int> = emptyMap()
        val method: Method =
            BrazeKit::class.java.getDeclaredMethod(
                "searchKeyInNestedMap",
                Map::class.java,
                Any::class.java,
            )
        method.isAccessible = true
        val result = method.invoke(kit, emptyMap, "1")
        Assert.assertEquals(null, result)
    }

    @Test
    fun testParseConsentMapping_When_Input_Is_Empty_Json() {
        val kit = MockBrazeKit()
        val emptyJson = ""
        val method: Method =
            BrazeKit::class.java.getDeclaredMethod(
                "parseConsentMapping",
                String::class.java,
            )
        method.isAccessible = true
        val result = method.invoke(kit, emptyJson)
        Assert.assertEquals(emptyMap<String, String>(), result)
    }

    @Test
    fun testParseConsentMapping_When_Input_Is_Invalid_Json() {
        val kit = MockBrazeKit()
        var jsonInput =
            "{'GDPR':{'marketing':'{:false,'timestamp':1711038269644:'Test consent'," +
                "'location':'17 Cherry Tree Lane','hardware_id':'IDFA:a5d934n0-232f-4afc-2e9a-3832d95zc702'}," +
                "'performance':'{'consented':true,'timestamp':1711038269644," +
                "'document':'parental_consent_agreement_v2','location':'17 Cherry Tree Lan 3'," +
                "'hardware_id':'IDFA:a5d934n0-232f-4afc-2e9a-3832d95zc702'}'}," +
                "'CCPA':'{'consented':true,'timestamp':1711038269644," +
                "'document':'ccpa_consent_agreement_v3','location':'17 Cherry Tree Lane'," +
                "'hardware_id':'IDFA:a5d934n0-232f-4afc-2e9a-3832d95zc702'}'}"
        val method: Method =
            BrazeKit::class.java.getDeclaredMethod(
                "parseConsentMapping",
                String::class.java,
            )
        method.isAccessible = true
        val result = method.invoke(kit, jsonInput)
        Assert.assertEquals(emptyMap<String, String>(), result)
    }

    @Test
    fun testParseConsentMapping_When_Input_Is_NULL() {
        val kit = MockBrazeKit()
        val method: Method =
            BrazeKit::class.java.getDeclaredMethod(
                "parseConsentMapping",
                String::class.java,
            )
        method.isAccessible = true
        val result = method.invoke(kit, null)
        Assert.assertEquals(emptyMap<String, String>(), result)
    }

    @Test
    fun onConsentStateUpdatedTest() {
        val kit = MockBrazeKit()
        val currentUser = braze.currentUser
        kit.configuration = MockKitConfiguration()
        val map = java.util.HashMap<String, String>()

        map["consentMappingSDK"] =
            "        [{\\\"jsmap\\\":null,\\\"map\\\":\\\"Performance\\\"," +
            "\\\"maptype\\\":\\\"ConsentPurposes\\\",\\\"value\\\":\\\"google_ad_user_data\\\"}," +
            "{\\\"jsmap\\\":null,\\\"map\\\":\\\"Marketing\\\"," +
            "\\\"maptype\\\":\\\"ConsentPurposes\\\",\\\"value\\\":\\\"google_ad_personalization\\\"}]"

        var kitConfiguration =
            MockKitConfiguration.createKitConfiguration(JSONObject().put("as", JSONObject(map.toMutableMap() as Map<*, *>)))
        kit.configuration = kitConfiguration

        val marketingConsent =
            GDPRConsent
                .builder(false)
                .document("Test consent")
                .location("17 Cherry Tree Lane")
                .hardwareId("IDFA:a5d934n0-232f-4afc-2e9a-3832d95zc702")
                .build()
        val state =
            ConsentState
                .builder()
                .addGDPRConsentState("Marketing", marketingConsent)
                .build()
        kit.onConsentStateUpdated(state, state)
        TestCase.assertEquals(
            false,
            currentUser.getCustomUserAttribute()["\$google_ad_personalization"],
        )
    }

    @Test
    fun onConsentStateUpdatedTest_When_Both_The_consents_Are_True() {
        val kit = MockBrazeKit()
        val currentUser = braze.currentUser
        kit.configuration = MockKitConfiguration()
        val map = java.util.HashMap<String, String>()

        map["consentMappingSDK"] =
            "        [{\\\"jsmap\\\":null,\\\"map\\\":\\\"Performance\\\"," +
            "\\\"maptype\\\":\\\"ConsentPurposes\\\",\\\"value\\\":\\\"google_ad_user_data\\\"}," +
            "{\\\"jsmap\\\":null,\\\"map\\\":\\\"Marketing\\\"," +
            "\\\"maptype\\\":\\\"ConsentPurposes\\\",\\\"value\\\":\\\"google_ad_personalization\\\"}]"

        var kitConfiguration =
            MockKitConfiguration.createKitConfiguration(JSONObject().put("as", JSONObject(map.toMutableMap() as Map<*, *>)))
        kit.configuration = kitConfiguration

        val marketingConsent =
            GDPRConsent
                .builder(true)
                .document("Test consent")
                .location("17 Cherry Tree Lane")
                .hardwareId("IDFA:a5d934n0-232f-4afc-2e9a-3832d95zc702")
                .build()

        val performanceConsent =
            GDPRConsent
                .builder(true)
                .document("parental_consent_agreement_v2")
                .location("17 Cherry Tree Lan 3")
                .hardwareId("IDFA:a5d934n0-232f-4afc-2e9a-3832d95zc702")
                .build()

        val state =
            ConsentState
                .builder()
                .addGDPRConsentState("Marketing", marketingConsent)
                .addGDPRConsentState("Performance", performanceConsent)
                .build()
        kit.onConsentStateUpdated(state, state)
        TestCase.assertEquals(true, currentUser.getCustomUserAttribute()["\$google_ad_user_data"])
        TestCase.assertEquals(
            true,
            currentUser.getCustomUserAttribute()["\$google_ad_personalization"],
        )
    }

    @Test
    fun onConsentStateUpdatedTest_When_No_DATA_From_Server() {
        val kit = MockBrazeKit()
        val currentUser = braze.currentUser
        kit.configuration = MockKitConfiguration()
        val marketingConsent =
            GDPRConsent
                .builder(true)
                .document("Test consent")
                .location("17 Cherry Tree Lane")
                .hardwareId("IDFA:a5d934n0-232f-4afc-2e9a-3832d95zc702")
                .build()

        val performanceConsent =
            GDPRConsent
                .builder(true)
                .document("parental_consent_agreement_v2")
                .location("17 Cherry Tree Lan 3")
                .hardwareId("IDFA:a5d934n0-232f-4afc-2e9a-3832d95zc702")
                .build()

        val state =
            ConsentState
                .builder()
                .addGDPRConsentState("Marketing", marketingConsent)
                .addGDPRConsentState("Performance", performanceConsent)
                .build()
        kit.onConsentStateUpdated(state, state)
        TestCase.assertEquals(0, currentUser.getCustomUserAttribute().size)
    }

    @Test
    fun testOnConsentStateUpdatedTest_No_consentMappingSDK() {
        val kit = MockBrazeKit()
        val currentUser = braze.currentUser
        kit.configuration = MockKitConfiguration()
        val map = java.util.HashMap<String, String>()
        map["includeEnrichedUserAttributes"] = "True"
        map["userIdentificationType"] = "MPID"
        map["ABKDisableAutomaticLocationCollectionKey"] = "False"
        map["defaultAdPersonalizationConsentSDK"] = "Denied"

        kit.configuration =
            KitConfiguration.createKitConfiguration(JSONObject().put("as", JSONObject(map.toMutableMap() as Map<*, *>)))

        val marketingConsent =
            GDPRConsent
                .builder(true)
                .document("Test consent")
                .location("17 Cherry Tree Lane")
                .hardwareId("IDFA:a5d934n0-232f-4afc-2e9a-3832d95zc702")
                .build()

        val performanceConsent =
            GDPRConsent
                .builder(true)
                .document("parental_consent_agreement_v2")
                .location("17 Cherry Tree Lan 3")
                .hardwareId("IDFA:a5d934n0-232f-4afc-2e9a-3832d95zc702")
                .build()

        val state =
            ConsentState
                .builder()
                .addGDPRConsentState("Marketing", marketingConsent)
                .addGDPRConsentState("Performance", performanceConsent)
                .build()
        kit.onConsentStateUpdated(state, state)

        TestCase.assertEquals(0, currentUser.getCustomUserAttribute().size)
    }

    @Test
    fun testPurchase_Forward_product_name() {
        var settings = HashMap<String, String?>()
        settings[BrazeKit.APPBOY_KEY] = "key"
        settings[BrazeKit.REPLACE_SKU_AS_PRODUCT_NAME] = "True"
        val kit = MockBrazeKit()

        kit.configuration =
            KitConfiguration.createKitConfiguration(JSONObject().put("as", JSONObject(settings as Map<*, *>)))
        kit.onKitCreate(settings, MockContextApplication())
        val product =
            Product
                .Builder("product name", "sku1", 4.5)
                .build()
        val commerceEvent =
            CommerceEvent
                .Builder(Product.CHECKOUT, product)
                .currency("Moon Dollars")
                .build()
        kit.logTransaction(commerceEvent, product)
        val braze = Braze
        val purchases = braze.purchases
        Assert.assertEquals(1, purchases.size.toLong())
        val purchase = purchases[0]
        Assert.assertEquals("product name", purchase.sku)
        Assert.assertNull(
            purchase.purchaseProperties.properties[CommerceEventUtils.Constants.ATT_ACTION_CURRENCY_CODE],
        )
    }

    @Test
    fun testPurchase_Forward_product_name_When_flag_IS_FALSE() {
        var settings = HashMap<String, String?>()
        settings[BrazeKit.APPBOY_KEY] = "key"
        settings[BrazeKit.REPLACE_SKU_AS_PRODUCT_NAME] = "False"
        val kit = MockBrazeKit()

        kit.configuration =
            KitConfiguration.createKitConfiguration(JSONObject().put("as", JSONObject(settings as Map<*, *>)))
        kit.onKitCreate(settings, MockContextApplication())
        val product =
            Product
                .Builder("product name", "sku1", 4.5)
                .build()
        val commerceEvent =
            CommerceEvent
                .Builder(Product.CHECKOUT, product)
                .currency("Moon Dollars")
                .build()
        kit.logTransaction(commerceEvent, product)
        val braze = Braze
        val purchases = braze.purchases
        Assert.assertEquals(1, purchases.size.toLong())
        val purchase = purchases[0]
        Assert.assertEquals("sku1", purchase.sku)
        Assert.assertNull(
            purchase.purchaseProperties.properties[CommerceEventUtils.Constants.ATT_ACTION_CURRENCY_CODE],
        )
    }

    @Test
    fun testPurchase_Forward_product_name_When_flag_IS_Null() {
        var settings = HashMap<String, String?>()
        settings[BrazeKit.APPBOY_KEY] = "key"
        val kit = MockBrazeKit()

        kit.configuration =
            KitConfiguration.createKitConfiguration(JSONObject().put("as", JSONObject(settings as Map<*, *>)))
        kit.onKitCreate(settings, MockContextApplication())
        val product =
            Product
                .Builder("product name", "sku1", 4.5)
                .build()
        val commerceEvent =
            CommerceEvent
                .Builder(Product.CHECKOUT, product)
                .currency("Moon Dollars")
                .build()
        kit.logTransaction(commerceEvent, product)
        val braze = Braze
        val purchases = braze.purchases
        Assert.assertEquals(1, purchases.size.toLong())
        val purchase = purchases[0]
        Assert.assertEquals("sku1", purchase.sku)
        Assert.assertNull(
            purchase.purchaseProperties.properties[CommerceEventUtils.Constants.ATT_ACTION_CURRENCY_CODE],
        )
    }

    private fun kitFilteringProductFields(
        vararg fields: String,
        settings: Map<String, String?> = emptyMap(),
    ): MockBrazeKit {
        val kitSettings = hashMapOf<String, String?>(BrazeKit.APPBOY_KEY to "key")
        kitSettings.putAll(settings)
        val kit = MockBrazeKit()
        kit.configuration =
            KitConfiguration.createKitConfiguration(JSONObject().put("as", JSONObject(kitSettings as Map<*, *>)))
        val filteredHashes = fields.map { KitUtils.hashForFiltering(it) }.toSet()
        kit.configuration.commerceEntityAttributeFilters[1] =
            object : SparseBooleanArray() {
                override fun get(
                    key: Int,
                    valueIfKeyNotFound: Boolean,
                ): Boolean = key !in filteredHashes && valueIfKeyNotFound
            }
        kit.onKitCreate(kitSettings, MockContextApplication())
        return kit
    }

    private fun purchaseOf(product: Product): CommerceEvent = CommerceEvent.Builder(Product.PURCHASE, product).build()

    @Test
    fun testPurchaseSendsFilteredPriceAsZero() {
        val kit = kitFilteringProductFields(CommerceEventUtils.Constants.ATT_PRODUCT_PRICE)
        val product = Product.Builder("product1", "1131331343", 13.0).quantity(2.0).build()

        val messages = kit.logEvent(purchaseOf(product))

        Assert.assertFalse(messages.isEmpty())
        Assert.assertEquals(1, Braze.purchases.size)
        val purchase = Braze.purchases[0]
        Assert.assertEquals("1131331343", purchase.sku)
        Assert.assertEquals(0, BigDecimal.ZERO.compareTo(purchase.unitPrice))
        Assert.assertEquals(2, purchase.quantity)
    }

    @Test
    fun testPurchaseSendsFilteredQuantityAsOne() {
        val kit = kitFilteringProductFields(CommerceEventUtils.Constants.ATT_PRODUCT_QUANTITY)
        val product = Product.Builder("product1", "1131331343", 13.0).quantity(5.0).build()

        kit.logEvent(purchaseOf(product))

        Assert.assertEquals(1, Braze.purchases[0].quantity)
        Assert.assertEquals(0, BigDecimal(13.0).compareTo(Braze.purchases[0].unitPrice))
    }

    @Test
    fun testPurchaseOmitsFilteredProductName() {
        val kit = kitFilteringProductFields(CommerceEventUtils.Constants.ATT_PRODUCT_NAME)
        val product = Product.Builder("product1", "1131331343", 13.0).build()

        kit.logEvent(purchaseOf(product))

        val purchase = Braze.purchases[0]
        Assert.assertEquals("1131331343", purchase.sku)
        Assert.assertFalse(
            purchase.purchaseProperties.properties.containsKey(CommerceEventUtils.Constants.ATT_PRODUCT_NAME),
        )
    }

    @Test
    fun testPurchaseDropsProductWithFilteredIdentifier() {
        val kit = kitFilteringProductFields(CommerceEventUtils.Constants.ATT_PRODUCT_ID)
        val product = Product.Builder("product1", "1131331343", 13.0).build()

        val messages = kit.logEvent(purchaseOf(product))

        Assert.assertTrue(messages.isEmpty())
        Assert.assertTrue(Braze.purchases.isEmpty())
    }

    @Test
    fun testPurchaseDropsProductWithFilteredNameWhenNameIsTheIdentifier() {
        val kit =
            kitFilteringProductFields(
                CommerceEventUtils.Constants.ATT_PRODUCT_NAME,
                settings = mapOf(BrazeKit.REPLACE_SKU_AS_PRODUCT_NAME to "True"),
            )
        val product = Product.Builder("product1", "1131331343", 13.0).build()

        val messages = kit.logEvent(purchaseOf(product))

        Assert.assertTrue(messages.isEmpty())
        Assert.assertTrue(Braze.purchases.isEmpty())
    }

    @Test
    fun testProductListOmitsFilteredPrice() {
        val kit = kitFilteringProductFields(CommerceEventUtils.Constants.ATT_PRODUCT_PRICE)
        val product = Product.Builder("product1", "1131331343", 13.0).build()

        val productJson = kit.getProductListParameters(listOf(product)).getJSONObject(0)

        Assert.assertEquals("1131331343", productJson.get(CommerceEventUtils.Constants.ATT_PRODUCT_ID))
        Assert.assertFalse(productJson.has(CommerceEventUtils.Constants.ATT_PRODUCT_PRICE))
        Assert.assertFalse(productJson.has(CommerceEventUtils.Constants.ATT_PRODUCT_TOTAL_AMOUNT))
        Assert.assertTrue(productJson.has(CommerceEventUtils.Constants.ATT_PRODUCT_QUANTITY))
    }

    @Test
    fun testExpandedCommerceEventOmitsFilteredPrice() {
        val kit = kitFilteringProductFields(CommerceEventUtils.Constants.ATT_PRODUCT_PRICE)
        val product = Product.Builder("product1", "1131331343", 13.0).build()

        kit.logEvent(CommerceEvent.Builder(Product.ADD_TO_CART, product).build())

        val itemProperties = Braze.events.values.single().properties
        Assert.assertEquals("1131331343", itemProperties[CommerceEventUtils.Constants.ATT_PRODUCT_ID])
        Assert.assertFalse(itemProperties.containsKey(CommerceEventUtils.Constants.ATT_PRODUCT_PRICE))
        Assert.assertFalse(itemProperties.containsKey(CommerceEventUtils.Constants.ATT_PRODUCT_TOTAL_AMOUNT))
    }

    @Test
    fun testBundledPurchaseReturnsSingleReportingMessage() {
        val kit = MockBrazeKit()
        kit.bundleCommerceEvents = true
        val product = Product.Builder("product name", "sku1", 4.5).quantity(2.0).build()
        val commerceEvent = CommerceEvent.Builder(Product.PURCHASE, product).build()

        val messages = kit.logEvent(commerceEvent)

        Assert.assertEquals(1, messages.size)
        Assert.assertEquals(1, Braze.purchases.size)
    }

    @Test
    fun testOnConsentStateUpdatedReconcilesRemovedPurposeToFalse() {
        val kit = MockBrazeKit()
        val currentUser = braze.currentUser
        val map = HashMap<String, String>()
        map["consentMappingSDK"] =
            "[{\\\"jsmap\\\":null,\\\"map\\\":\\\"Performance\\\"," +
            "\\\"maptype\\\":\\\"ConsentPurposes\\\",\\\"value\\\":\\\"google_ad_user_data\\\"}," +
            "{\\\"jsmap\\\":null,\\\"map\\\":\\\"Marketing\\\"," +
            "\\\"maptype\\\":\\\"ConsentPurposes\\\",\\\"value\\\":\\\"google_ad_personalization\\\"}]"
        kit.configuration =
            MockKitConfiguration.createKitConfiguration(
                JSONObject().put("as", JSONObject(map as Map<*, *>)),
            )

        val granted = GDPRConsent.builder(true).document("doc").build()
        val bothGranted =
            ConsentState
                .builder()
                .addGDPRConsentState("Marketing", granted)
                .addGDPRConsentState("Performance", granted)
                .build()
        kit.onConsentStateUpdated(ConsentState.builder().build(), bothGranted)
        Assert.assertEquals(true, currentUser.getCustomUserAttribute()["\$google_ad_personalization"])
        Assert.assertEquals(true, currentUser.getCustomUserAttribute()["\$google_ad_user_data"])

        val marketingRemoved =
            ConsentState
                .builder()
                .addGDPRConsentState("Performance", granted)
                .build()
        kit.onConsentStateUpdated(bothGranted, marketingRemoved)
        Assert.assertEquals(false, currentUser.getCustomUserAttribute()["\$google_ad_personalization"])
        Assert.assertEquals(true, currentUser.getCustomUserAttribute()["\$google_ad_user_data"])

        val cleared = ConsentState.builder().build()
        kit.onConsentStateUpdated(marketingRemoved, cleared)
        Assert.assertEquals(false, currentUser.getCustomUserAttribute()["\$google_ad_personalization"])
        Assert.assertEquals(false, currentUser.getCustomUserAttribute()["\$google_ad_user_data"])
    }

    @Test
    fun testConsentUpdateRetriesAfterCurrentUserLookupFailure() {
        val kit = MockBrazeKit()
        val currentUser = braze.currentUser
        val user1 = MockUser(emptyMap(), userId = 101L)
        Mockito.`when`(MParticle.getInstance()!!.Identity().currentUser).thenReturn(user1)

        val map = HashMap<String, String>()
        map["consentMappingSDK"] =
            "[{\\\"jsmap\\\":null,\\\"map\\\":\\\"Marketing\\\"," +
            "\\\"maptype\\\":\\\"ConsentPurposes\\\",\\\"value\\\":\\\"google_ad_personalization\\\"}]"
        kit.configuration =
            MockKitConfiguration.createKitConfiguration(
                JSONObject().put("as", JSONObject(map as Map<*, *>)),
            )

        val grantedState =
            ConsentState
                .builder()
                .addGDPRConsentState("Marketing", GDPRConsent.builder(true).build())
                .build()
        kit.onConsentStateUpdated(ConsentState.builder().build(), grantedState)
        Assert.assertEquals(true, currentUser.getCustomUserAttribute()["\$google_ad_personalization"])

        Braze.failCurrentUserLookup = true
        val deniedState =
            ConsentState
                .builder()
                .addGDPRConsentState("Marketing", GDPRConsent.builder(false).build())
                .build()
        kit.onConsentStateUpdated(grantedState, deniedState)
        Assert.assertEquals(true, currentUser.getCustomUserAttribute()["\$google_ad_personalization"])

        Braze.failCurrentUserLookup = false
        kit.onUserIdentified(user1)
        Assert.assertEquals(false, currentUser.getCustomUserAttribute()["\$google_ad_personalization"])
    }

    @Test
    fun testOnSetAllUserAttributesTracksCompletionPerUser() {
        val kit = MockBrazeKit()
        val prefs = MockSharedPreferences()
        Mockito
            .`when`(kit.context.getSharedPreferences(Mockito.anyString(), Mockito.anyInt()))
            .thenReturn(prefs)

        val user1 = MockUser(emptyMap(), userId = 1001L)
        val user2 = MockUser(emptyMap(), userId = 2002L)
        Mockito.`when`(MParticle.getInstance()!!.Identity().currentUser).thenReturn(user1)

        kit.onSetAllUserAttributes(
            mutableMapOf("tier" to "gold"),
            mutableMapOf("tags" to mutableListOf("a", "b")),
        )
        Assert.assertEquals("gold", Braze.currentUser.customUserAttributes["tier"])
        Assert.assertEquals(listOf("a", "b"), Braze.currentUser.customAttributeArray["tags"])

        Braze.currentUser.customUserAttributes.clear()
        Braze.currentUser.customAttributeArray.clear()

        // Same user should not re-sync once marked complete.
        kit.onSetAllUserAttributes(
            mutableMapOf("tier" to "platinum"),
            mutableMapOf("tags" to mutableListOf("c")),
        )
        Assert.assertFalse(Braze.currentUser.customUserAttributes.containsKey("tier"))
        Assert.assertFalse(Braze.currentUser.customAttributeArray.containsKey("tags"))

        // Switching to a second user must sync that user's initial attributes.
        Mockito.`when`(MParticle.getInstance()!!.Identity().currentUser).thenReturn(user2)
        kit.onSetAllUserAttributes(
            mutableMapOf("tier" to "silver"),
            mutableMapOf("tags" to mutableListOf("x", "y")),
        )
        Assert.assertEquals("silver", Braze.currentUser.customUserAttributes["tier"])
        Assert.assertEquals(listOf("x", "y"), Braze.currentUser.customAttributeArray["tags"])
    }

    @Test
    fun testOnSetAllUserAttributesFailureRetainsWorkAndRecovers() {
        val kit = MockBrazeKit()
        val prefs = MockSharedPreferences()
        Mockito
            .`when`(kit.context.getSharedPreferences(Mockito.anyString(), Mockito.anyInt()))
            .thenReturn(prefs)

        val user1 = MockUser(emptyMap(), userId = 3003L)
        Mockito.`when`(MParticle.getInstance()!!.Identity().currentUser).thenReturn(user1)

        Braze.failCurrentUserLookup = true
        kit.onSetAllUserAttributes(
            mutableMapOf("segment" to "vip"),
            mutableMapOf("interests" to mutableListOf("books")),
        )
        Assert.assertFalse(Braze.currentUser.customUserAttributes.containsKey("segment"))
        Assert.assertFalse(Braze.currentUser.customAttributeArray.containsKey("interests"))
        Assert.assertFalse(prefs.getBoolean("appboy::has_synced_attributes::3003", false))

        Braze.failCurrentUserLookup = false
        kit.onUserIdentified(user1)
        Assert.assertEquals("vip", Braze.currentUser.customUserAttributes["segment"])
        Assert.assertEquals(listOf("books"), Braze.currentUser.customAttributeArray["interests"])
        Assert.assertTrue(prefs.getBoolean("appboy::has_synced_attributes::3003", false))
    }

    @Test
    fun testDobParsingSupportsLeapDayAndRejectsInvalidDates() {
        val kit = MockBrazeKit()

        kit.onSetUserAttribute("dob", "2024-02-29")
        Assert.assertEquals(2024, Braze.currentUser.dobYear)
        Assert.assertEquals(Month.FEBRUARY, Braze.currentUser.dobMonth)
        Assert.assertEquals(29, Braze.currentUser.dobDay)

        Braze.currentUser.dobYear = -1
        Braze.currentUser.dobMonth = null
        Braze.currentUser.dobDay = -1

        kit.onSetUserAttribute("dob", "2023-02-29")
        Assert.assertEquals(-1, Braze.currentUser.dobYear)

        kit.onSetUserAttribute("dob", "2023-13-01")
        Assert.assertEquals(-1, Braze.currentUser.dobYear)

        kit.onSetUserAttribute("dob", "not-a-date")
        Assert.assertEquals(-1, Braze.currentUser.dobYear)
    }

    @Test
    fun testMalformedSubscriptionGroupMappingDoesNotThrowOnKitCreate() {
        val kit = MockBrazeKit()
        val settings = HashMap<String, String>()
        settings[BrazeKit.APPBOY_KEY] = "test-api-key"
        settings[BrazeKit.SUBSCRIPTION_GROUP_MAPPING] = "{\"map\":\"k\",\"value\":\"v\"}"

        kit.onKitCreate(settings, MockContextApplication())

        Assert.assertEquals(emptyMap<String, String>(), kit.subscriptionGroupIds)
    }

    @Test
    fun testUnrecordedConsentPurposeIsNotOverwrittenOnStartOrUnrelatedUpdate() {
        val kit = MockBrazeKit()
        val currentUser = braze.currentUser
        val map = HashMap<String, String>()
        map["consentMappingSDK"] =
            "[{\\\"jsmap\\\":null,\\\"map\\\":\\\"Performance\\\"," +
            "\\\"maptype\\\":\\\"ConsentPurposes\\\",\\\"value\\\":\\\"google_ad_user_data\\\"}," +
            "{\\\"jsmap\\\":null,\\\"map\\\":\\\"Marketing\\\"," +
            "\\\"maptype\\\":\\\"ConsentPurposes\\\",\\\"value\\\":\\\"google_ad_personalization\\\"}]"
        kit.configuration =
            MockKitConfiguration.createKitConfiguration(
                JSONObject().put("as", JSONObject(map as Map<*, *>)),
            )

        val emptyConsent = ConsentState.builder().build()
        val mpUser = MockUser(emptyMap(), userId = 4004L)
        mpUser.setConsentState(emptyConsent)
        Mockito.`when`(MParticle.getInstance()!!.Identity().currentUser).thenReturn(mpUser)

        val settings = HashMap<String, String>()
        settings[BrazeKit.APPBOY_KEY] = "test-api-key"
        settings["consentMappingSDK"] = map["consentMappingSDK"]!!
        kit.onKitCreate(settings, MockContextApplication())
        Assert.assertFalse(currentUser.getCustomUserAttribute().containsKey("\$google_ad_user_data"))
        Assert.assertFalse(currentUser.getCustomUserAttribute().containsKey("\$google_ad_personalization"))

        // Unrelated consent update where neither mapped purpose was ever recorded must leave both untouched.
        val otherPurposeOnly =
            ConsentState
                .builder()
                .addGDPRConsentState("Analytics", GDPRConsent.builder(true).build())
                .build()
        kit.onConsentStateUpdated(emptyConsent, otherPurposeOnly)
        Assert.assertFalse(currentUser.getCustomUserAttribute().containsKey("\$google_ad_user_data"))
        Assert.assertFalse(currentUser.getCustomUserAttribute().containsKey("\$google_ad_personalization"))
    }

    @Test
    fun testOnSetAllUserAttributesUpgradeDoesNotSkipSyncForCurrentUser() {
        val kit = MockBrazeKit()
        val prefs = MockSharedPreferences()
        // Legacy Braze 43 unscoped flag set by an earlier user before upgrade.
        prefs.edit().putBoolean("appboy::has_synced_attributes", true).apply()
        Mockito
            .`when`(kit.context.getSharedPreferences(Mockito.anyString(), Mockito.anyInt()))
            .thenReturn(prefs)

        val currentAccount = MockUser(emptyMap(), userId = 6006L)
        Mockito.`when`(MParticle.getInstance()!!.Identity().currentUser).thenReturn(currentAccount)

        // With no per-user evidence for currentAccount, upgrade syncs non-subscription attributes
        // while preserving Braze-side email and push unsubscribe state.
        Braze.currentUser.setEmailNotificationSubscriptionType(NotificationSubscriptionType.UNSUBSCRIBED)
        Braze.currentUser.setPushNotificationSubscriptionType(NotificationSubscriptionType.UNSUBSCRIBED)
        kit.onSetAllUserAttributes(
            mutableMapOf(
                "tier" to "current-silver",
                "email_subscribe" to "opted_in",
                "push_subscribe" to "opted_in",
            ),
            mutableMapOf("tags" to mutableListOf("fresh")),
        )
        Assert.assertEquals("current-silver", Braze.currentUser.customUserAttributes["tier"])
        Assert.assertEquals(listOf("fresh"), Braze.currentUser.customAttributeArray["tags"])
        Assert.assertEquals(
            NotificationSubscriptionType.UNSUBSCRIBED,
            Braze.currentUser.emailNotificationSubscriptionType,
        )
        Assert.assertEquals(
            NotificationSubscriptionType.UNSUBSCRIBED,
            Braze.currentUser.pushNotificationSubscriptionType,
        )
        Assert.assertTrue(prefs.getBoolean("appboy::has_synced_attributes::6006", false))
        Assert.assertTrue(prefs.getBoolean("appboy::has_synced_attributes", false))

        // Subsequent calls for the same user skip once per-user completion is recorded.
        Braze.currentUser.customUserAttributes.clear()
        Braze.currentUser.customAttributeArray.clear()
        kit.onSetAllUserAttributes(
            mutableMapOf("tier" to "should-not-resync"),
            mutableMapOf("tags" to mutableListOf("ignored")),
        )
        Assert.assertFalse(Braze.currentUser.customUserAttributes.containsKey("tier"))
        Assert.assertFalse(Braze.currentUser.customAttributeArray.containsKey("tags"))
    }

    @Test
    fun testUserSwitchDoesNotWriteAttributesOrConsentToPreviousBrazeUser() {
        val kit = MockBrazeKit()
        val prefs = MockSharedPreferences()
        Mockito
            .`when`(kit.context.getSharedPreferences(Mockito.anyString(), Mockito.anyInt()))
            .thenReturn(prefs)

        val map = HashMap<String, String>()
        map["consentMappingSDK"] =
            "[{\\\"jsmap\\\":null,\\\"map\\\":\\\"Marketing\\\"," +
            "\\\"maptype\\\":\\\"ConsentPurposes\\\",\\\"value\\\":\\\"google_ad_personalization\\\"}]"
        kit.configuration =
            MockKitConfiguration.createKitConfiguration(
                JSONObject().put("as", JSONObject(map as Map<*, *>)),
            )
        kit.isMpidIdentityType = true

        val userB = MockUser(emptyMap(), userId = 7002L)
        Braze.currentUser.userId = "7001"
        Mockito.`when`(MParticle.getInstance()!!.Identity().currentUser).thenReturn(userB)

        // While Braze is still on user A, user B's full sync and consent must be retained, not written to user A.
        kit.onSetAllUserAttributes(
            mutableMapOf("tier" to "user-b-tier"),
            mutableMapOf("tags" to mutableListOf("b-tag")),
        )
        val marketingGranted =
            ConsentState
                .builder()
                .addGDPRConsentState("Marketing", GDPRConsent.builder(true).build())
                .build()
        userB.setConsentState(marketingGranted)
        kit.onConsentStateUpdated(
            ConsentState.builder().build(),
            marketingGranted,
        )
        Assert.assertFalse(Braze.currentUser.customUserAttributes.containsKey("tier"))
        Assert.assertFalse(Braze.currentUser.customAttributeArray.containsKey("tags"))
        Assert.assertFalse(Braze.currentUser.customUserAttributes.containsKey("\$google_ad_personalization"))
        Assert.assertFalse(prefs.getBoolean("appboy::has_synced_attributes::7002", false))

        // onUserIdentified before changeUser must also not leak to user A.
        kit.onUserIdentified(userB)
        Assert.assertFalse(Braze.currentUser.customUserAttributes.containsKey("tier"))

        // Once onLoginCompleted runs updateUser -> changeUser("7002"), retained updates flush to user B.
        kit.onLoginCompleted(userB, null)
        Assert.assertEquals("7002", Braze.currentUser.userId)
        Assert.assertEquals("user-b-tier", Braze.currentUser.customUserAttributes["tier"])
        Assert.assertEquals(listOf("b-tag"), Braze.currentUser.customAttributeArray["tags"])
        Assert.assertEquals(true, Braze.currentUser.customUserAttributes["\$google_ad_personalization"])
        Assert.assertTrue(prefs.getBoolean("appboy::has_synced_attributes::7002", false))
    }

    @Test
    fun testLoggedOutUserWithoutConfiguredIdentityWritesConsentAndDropsBulkAttributes() {
        val kit = MockBrazeKit()
        val prefs = MockSharedPreferences()
        Mockito
            .`when`(kit.context.getSharedPreferences(Mockito.anyString(), Mockito.anyInt()))
            .thenReturn(prefs)

        val map = HashMap<String, String>()
        map["consentMappingSDK"] =
            "[{\\\"jsmap\\\":null,\\\"map\\\":\\\"Marketing\\\"," +
            "\\\"maptype\\\":\\\"ConsentPurposes\\\",\\\"value\\\":\\\"google_ad_personalization\\\"}]"
        kit.configuration =
            MockKitConfiguration.createKitConfiguration(
                JSONObject().put("as", JSONObject(map as Map<*, *>)),
            )
        kit.identityType = MParticle.IdentityType.CustomerId

        // Braze stays on the previously logged-in user after logout while mParticle switches to an anonymous MPID.
        Braze.currentUser.userId = "customer-a"
        val anonymousUser = MockUser(emptyMap(), userId = 8001L)
        Mockito.`when`(MParticle.getInstance()!!.Identity().currentUser).thenReturn(anonymousUser)

        // Bulk attribute sync for the anonymous MPID must not overwrite customer-a or stay pending.
        kit.onSetAllUserAttributes(
            mutableMapOf("tier" to "anon-tier"),
            mutableMapOf("tags" to mutableListOf("anon-tag")),
        )
        Assert.assertFalse(Braze.currentUser.customUserAttributes.containsKey("tier"))
        Assert.assertFalse(Braze.currentUser.customAttributeArray.containsKey("tags"))
        Assert.assertFalse(prefs.getBoolean("appboy::has_synced_attributes::8001", false))

        val granted =
            ConsentState
                .builder()
                .addGDPRConsentState("Marketing", GDPRConsent.builder(true).build())
                .build()
        val revoked =
            ConsentState
                .builder()
                .addGDPRConsentState("Marketing", GDPRConsent.builder(false).build())
                .build()

        // Under per-user consent, neither an anonymous grant nor an anonymous denial may overwrite customer-a.
        Mockito.`when`(MParticle.getInstance()!!.isDeviceBasedConsentEnabled()).thenReturn(false)
        Braze.currentUser.setCustomUserAttribute("\$google_ad_personalization", true)
        kit.onConsentStateUpdated(granted, revoked)
        Assert.assertEquals(true, Braze.currentUser.customUserAttributes["\$google_ad_personalization"])

        Braze.currentUser.setCustomUserAttribute("\$google_ad_personalization", false)
        kit.onConsentStateUpdated(revoked, granted)
        Assert.assertEquals(false, Braze.currentUser.customUserAttributes["\$google_ad_personalization"])

        // Queued per-user anonymous consent flushed after lookup recovery must also not overwrite customer-a.
        try {
            Braze.failCurrentUserLookup = true
            kit.onConsentStateUpdated(revoked, granted)
        } finally {
            Braze.failCurrentUserLookup = false
        }
        kit.onUserIdentified(anonymousUser)
        Assert.assertEquals(false, Braze.currentUser.customUserAttributes["\$google_ad_personalization"])

        // Under device-based consent, a device-wide denial applies to the active Braze profile.
        Mockito.`when`(MParticle.getInstance()!!.isDeviceBasedConsentEnabled()).thenReturn(true)
        Braze.currentUser.setCustomUserAttribute("\$google_ad_personalization", true)
        kit.onConsentStateUpdated(granted, revoked)
        Assert.assertEquals(false, Braze.currentUser.customUserAttributes["\$google_ad_personalization"])
        Mockito.`when`(MParticle.getInstance()!!.isDeviceBasedConsentEnabled()).thenReturn(false)

        // A direct MParticle.setDeviceConsentState() denial applies even with isDeviceBasedConsentEnabled() off.
        val internal = Mockito.mock(MParticle.Internal::class.java)
        val configManager = Mockito.mock(ConfigManager::class.java)
        Mockito.`when`(MParticle.getInstance()!!.Internal()).thenReturn(internal)
        Mockito.`when`(internal.configManager).thenReturn(configManager)
        Mockito.`when`(configManager.hasDeviceConsentOverride()).thenReturn(true)
        val manager =
            object : MockKitManagerImpl() {
                override fun reloadKits() {}
            }
        manager.providers[MParticle.ServiceProviders.APPBOY] = kit
        Braze.currentUser.setCustomUserAttribute("\$google_ad_personalization", true)
        manager.onConsentStateUpdated(granted, revoked, anonymousUser.id)
        Assert.assertEquals(false, Braze.currentUser.customUserAttributes["\$google_ad_personalization"])
        Mockito.`when`(configManager.hasDeviceConsentOverride()).thenReturn(false)
    }

    @Test
    fun testReturningUserReconcilesRemovedConsentPurposeWhileInactive() {
        val kit = MockBrazeKit()
        val prefs = MockSharedPreferences()
        Mockito
            .`when`(kit.context.getSharedPreferences(Mockito.anyString(), Mockito.anyInt()))
            .thenReturn(prefs)

        val map = HashMap<String, String>()
        map["consentMappingSDK"] =
            "[{\\\"jsmap\\\":null,\\\"map\\\":\\\"Marketing\\\"," +
            "\\\"maptype\\\":\\\"ConsentPurposes\\\",\\\"value\\\":\\\"google_ad_personalization\\\"}]"
        kit.configuration =
            MockKitConfiguration.createKitConfiguration(
                JSONObject().put("as", JSONObject(map as Map<*, *>)),
            )
        kit.identityType = MParticle.IdentityType.CustomerId

        val granted =
            ConsentState
                .builder()
                .addGDPRConsentState("Marketing", GDPRConsent.builder(true).build())
                .build()
        val removed = ConsentState.builder().build()

        // User A is active and has Marketing granted and synced to Braze.
        val userA = MockUser(mapOf(MParticle.IdentityType.CustomerId to "customer-a"), userId = 8201L)
        userA.setConsentState(granted)
        Mockito.`when`(MParticle.getInstance()!!.Identity().currentUser).thenReturn(userA)
        kit.onLoginCompleted(userA, null)
        Assert.assertEquals("customer-a", Braze.currentUser.userId)
        Assert.assertEquals(true, Braze.currentUser.customUserAttributes["\$google_ad_personalization"])

        // Switch to User B, then remove Marketing from User A's consent state while User A is inactive.
        val userB = MockUser(mapOf(MParticle.IdentityType.CustomerId to "customer-b"), userId = 8202L)
        Mockito.`when`(MParticle.getInstance()!!.Identity().currentUser).thenReturn(userB)
        kit.onLoginCompleted(userB, null)
        userA.setConsentState(removed)

        // When User A logs back in with the purpose removed (not explicitly false), Braze is reconciled to false.
        Braze.currentUser.setCustomUserAttribute("\$google_ad_personalization", true)
        Mockito.`when`(MParticle.getInstance()!!.Identity().currentUser).thenReturn(userA)
        kit.onLoginCompleted(userA, null)
        Assert.assertEquals("customer-a", Braze.currentUser.userId)
        Assert.assertEquals(false, Braze.currentUser.customUserAttributes["\$google_ad_personalization"])
    }

    @Test
    fun testReturningUserReconcilesSavedConsentWithdrawal() {
        val kit = MockBrazeKit()
        val prefs = MockSharedPreferences()
        Mockito
            .`when`(kit.context.getSharedPreferences(Mockito.anyString(), Mockito.anyInt()))
            .thenReturn(prefs)

        val map = HashMap<String, String>()
        map["consentMappingSDK"] =
            "[{\\\"jsmap\\\":null,\\\"map\\\":\\\"Marketing\\\"," +
            "\\\"maptype\\\":\\\"ConsentPurposes\\\",\\\"value\\\":\\\"google_ad_personalization\\\"}]"
        kit.configuration =
            MockKitConfiguration.createKitConfiguration(
                JSONObject().put("as", JSONObject(map as Map<*, *>)),
            )
        kit.identityType = MParticle.IdentityType.CustomerId

        // User A returns with a saved withdrawal recorded while inactive.
        Braze.currentUser.userId = "customer-b"
        Braze.currentUser.setCustomUserAttribute("\$google_ad_personalization", true)
        val returningUser = MockUser(mapOf(MParticle.IdentityType.CustomerId to "customer-a"), userId = 8101L)
        returningUser.setConsentState(
            ConsentState
                .builder()
                .addGDPRConsentState("Marketing", GDPRConsent.builder(false).build())
                .build(),
        )
        Mockito.`when`(MParticle.getInstance()!!.Identity().currentUser).thenReturn(returningUser)

        kit.onLoginCompleted(returningUser, null)
        Assert.assertEquals("customer-a", Braze.currentUser.userId)
        Assert.assertEquals(false, Braze.currentUser.customUserAttributes["\$google_ad_personalization"])
    }

    @Test
    fun testStaleMpidDispatchDoesNotWriteAttributesOrConsentToNewUser() {
        val kit = MockBrazeKit()
        val prefs = MockSharedPreferences()
        Mockito
            .`when`(kit.context.getSharedPreferences(Mockito.anyString(), Mockito.anyInt()))
            .thenReturn(prefs)

        val map = HashMap<String, String>()
        map["consentMappingSDK"] =
            "[{\\\"jsmap\\\":null,\\\"map\\\":\\\"Marketing\\\"," +
            "\\\"maptype\\\":\\\"ConsentPurposes\\\",\\\"value\\\":\\\"google_ad_personalization\\\"}]"
        kit.configuration =
            MockKitConfiguration.createKitConfiguration(
                JSONObject().put("as", JSONObject(map as Map<*, *>)),
            )
        kit.isMpidIdentityType = true

        val userB = MockUser(emptyMap(), userId = 9002L)
        Braze.currentUser.userId = "9002"
        Mockito.`when`(MParticle.getInstance()!!.Identity().currentUser).thenReturn(userB)

        val manager =
            object : MockKitManagerImpl() {
                override fun reloadKits() {}
            }
        manager.providers[MParticle.ServiceProviders.APPBOY] = kit

        // Delayed attribute snapshot from user A (9001) arrives after switching to user B (9002).
        manager.onUserAttributesReceived(
            mutableMapOf("tier" to "user-a-tier"),
            mutableMapOf("tags" to mutableListOf("user-a-tag")),
            9001L,
        )
        Assert.assertFalse(Braze.currentUser.customUserAttributes.containsKey("tier"))
        Assert.assertFalse(Braze.currentUser.customAttributeArray.containsKey("tags"))
        Assert.assertFalse(prefs.getBoolean("appboy::has_synced_attributes::9002", false))

        // Consent update for user A (9001) must not write to user B (9002).
        manager.onConsentStateUpdated(
            ConsentState.builder().build(),
            ConsentState
                .builder()
                .addGDPRConsentState("Marketing", GDPRConsent.builder(false).build())
                .build(),
            9001L,
        )
        Assert.assertFalse(Braze.currentUser.customUserAttributes.containsKey("\$google_ad_personalization"))

        // Matching dispatch for user B (9002) succeeds.
        manager.onUserAttributesReceived(
            mutableMapOf("tier" to "user-b-tier"),
            mutableMapOf("tags" to mutableListOf("user-b-tag")),
            9002L,
        )
        Assert.assertEquals("user-b-tier", Braze.currentUser.customUserAttributes["tier"])
        Assert.assertEquals(listOf("user-b-tag"), Braze.currentUser.customAttributeArray["tags"])
        Assert.assertTrue(prefs.getBoolean("appboy::has_synced_attributes::9002", false))
    }

    @Test
    fun testCustomerIdChangeOnSameMpidSyncsNewBrazeProfile() {
        val kit = MockBrazeKit()
        val prefs = MockSharedPreferences()
        Mockito
            .`when`(kit.context.getSharedPreferences(Mockito.anyString(), Mockito.anyInt()))
            .thenReturn(prefs)
        kit.identityType = IdentityType.CustomerId

        val userProfileA = MockUser(mapOf(IdentityType.CustomerId to "cust-a"), userId = 9500L)
        Mockito.`when`(MParticle.getInstance()!!.Identity().currentUser).thenReturn(userProfileA)
        kit.onLoginCompleted(userProfileA, null)
        kit.onSetAllUserAttributes(
            mutableMapOf("tier" to "gold"),
            mutableMapOf("tags" to mutableListOf("a")),
        )
        Assert.assertEquals("gold", Braze.currentUser.customUserAttributes["tier"])
        Assert.assertTrue(prefs.getBoolean("appboy::has_synced_attributes::9500::cust-a", false))

        Braze.currentUser.customUserAttributes.clear()
        Braze.currentUser.customAttributeArray.clear()

        // Same MPID 9500 modifies CustomerId to "cust-b"; new Braze profile must still receive initial sync.
        val userProfileB = MockUser(mapOf(IdentityType.CustomerId to "cust-b"), userId = 9500L)
        Mockito.`when`(MParticle.getInstance()!!.Identity().currentUser).thenReturn(userProfileB)
        kit.onModifyCompleted(userProfileB, null)
        kit.onSetAllUserAttributes(
            mutableMapOf("tier" to "platinum"),
            mutableMapOf("tags" to mutableListOf("b")),
        )
        Assert.assertEquals("cust-b", Braze.currentUser.userId)
        Assert.assertEquals("platinum", Braze.currentUser.customUserAttributes["tier"])
        Assert.assertEquals(listOf("b"), Braze.currentUser.customAttributeArray["tags"])
        Assert.assertTrue(prefs.getBoolean("appboy::has_synced_attributes::9500::cust-b", false))
    }

    @Test
    fun testDeviceOverrideDoesNotFlushPerUserPendingConsentOrReplayStaleGrant() {
        val kit = MockBrazeKit()
        val prefs = MockSharedPreferences()
        Mockito
            .`when`(kit.context.getSharedPreferences(Mockito.anyString(), Mockito.anyInt()))
            .thenReturn(prefs)

        val map = HashMap<String, String>()
        map["consentMappingSDK"] =
            "[{\\\"jsmap\\\":null,\\\"map\\\":\\\"Marketing\\\"," +
            "\\\"maptype\\\":\\\"ConsentPurposes\\\",\\\"value\\\":\\\"google_ad_personalization\\\"}," +
            "{\\\"jsmap\\\":null,\\\"map\\\":\\\"Analytics\\\"," +
            "\\\"maptype\\\":\\\"ConsentPurposes\\\",\\\"value\\\":\\\"google_ad_user_data\\\"}]"
        kit.configuration =
            MockKitConfiguration.createKitConfiguration(
                JSONObject().put("as", JSONObject(map as Map<*, *>)),
            )
        kit.identityType = IdentityType.CustomerId

        // User A is logged into Braze, then logs out to an anonymous MPID without CustomerId.
        Braze.currentUser.userId = "customer-a"
        Braze.currentUser.setCustomUserAttribute("\$google_ad_personalization", false)
        Braze.currentUser.setCustomUserAttribute("\$google_ad_user_data", true)
        val anonymousUser = MockUser(emptyMap(), userId = 9601L)
        Mockito.`when`(MParticle.getInstance()!!.Identity().currentUser).thenReturn(anonymousUser)

        val internal = Mockito.mock(MParticle.Internal::class.java)
        val configManager = Mockito.mock(ConfigManager::class.java)
        Mockito.`when`(MParticle.getInstance()!!.Internal()).thenReturn(internal)
        Mockito.`when`(internal.configManager).thenReturn(configManager)
        Mockito.`when`(MParticle.getInstance()!!.isDeviceBasedConsentEnabled()).thenReturn(false)
        Mockito.`when`(configManager.hasDeviceConsentOverride()).thenReturn(false)

        val marketingGranted =
            ConsentState
                .builder()
                .addGDPRConsentState("Marketing", GDPRConsent.builder(true).build())
                .build()
        val analyticsDenied =
            ConsentState
                .builder()
                .addGDPRConsentState("Analytics", GDPRConsent.builder(false).build())
                .build()
        val marketingDenied =
            ConsentState
                .builder()
                .addGDPRConsentState("Marketing", GDPRConsent.builder(false).build())
                .build()

        // Anonymous user records a per-user grant for Marketing (retained under anonymousUser, not written to customer-a).
        kit.onConsentStateUpdated(ConsentState.builder().build(), marketingGranted)
        Assert.assertEquals(false, Braze.currentUser.customUserAttributes["\$google_ad_personalization"])

        // A direct device consent override for Analytics applies to Braze, and a subsequent flush for anonymousUser
        // must NOT flush the earlier per-user Marketing grant to customer-a.
        Mockito.`when`(configManager.hasDeviceConsentOverride()).thenReturn(true)
        val manager =
            object : MockKitManagerImpl() {
                override fun reloadKits() {}
            }
        manager.providers[MParticle.ServiceProviders.APPBOY] = kit
        manager.onConsentStateUpdated(ConsentState.builder().build(), analyticsDenied, anonymousUser.id)
        Assert.assertEquals(false, Braze.currentUser.customUserAttributes["\$google_ad_user_data"])
        Assert.assertEquals(false, Braze.currentUser.customUserAttributes["\$google_ad_personalization"])

        kit.onUserIdentified(anonymousUser)
        Assert.assertEquals(false, Braze.currentUser.customUserAttributes["\$google_ad_personalization"])

        // A direct device denial for Marketing clears any stale pending grant for Marketing so a later flush
        // cannot overwrite the denial with the older retained grant.
        Braze.currentUser.setCustomUserAttribute("\$google_ad_personalization", true)
        manager.onConsentStateUpdated(marketingGranted, marketingDenied, anonymousUser.id)
        Assert.assertEquals(false, Braze.currentUser.customUserAttributes["\$google_ad_personalization"])

        kit.onUserIdentified(anonymousUser)
        Assert.assertEquals(false, Braze.currentUser.customUserAttributes["\$google_ad_personalization"])
        Mockito.`when`(configManager.hasDeviceConsentOverride()).thenReturn(false)
    }

    @Test
    fun testDeviceScopedConsentAppliesToLoggingInUserAfterIdentityChange() {
        val kit = MockBrazeKit()
        val prefs = MockSharedPreferences()
        Mockito
            .`when`(kit.context.getSharedPreferences(Mockito.anyString(), Mockito.anyInt()))
            .thenReturn(prefs)

        val map = HashMap<String, String>()
        map["consentMappingSDK"] =
            "[{\\\"jsmap\\\":null,\\\"map\\\":\\\"Marketing\\\"," +
            "\\\"maptype\\\":\\\"ConsentPurposes\\\",\\\"value\\\":\\\"google_ad_personalization\\\"}]"
        kit.configuration =
            MockKitConfiguration.createKitConfiguration(
                JSONObject().put("as", JSONObject(map as Map<*, *>)),
            )
        kit.identityType = IdentityType.CustomerId

        // Braze is still on customer-a while customer-b is current (PENDING_IDENTITY_CHANGE).
        Braze.currentUser.userId = "customer-a"
        val userB = MockUser(mapOf(IdentityType.CustomerId to "customer-b"), userId = 9602L)
        Mockito.`when`(MParticle.getInstance()!!.Identity().currentUser).thenReturn(userB)
        Mockito.`when`(MParticle.getInstance()!!.isDeviceBasedConsentEnabled()).thenReturn(true)

        val denied =
            ConsentState
                .builder()
                .addGDPRConsentState("Marketing", GDPRConsent.builder(false).build())
                .build()
        kit.onConsentStateUpdated(ConsentState.builder().build(), denied)
        Assert.assertEquals(false, Braze.currentUser.customUserAttributes["\$google_ad_personalization"])

        // Once Braze switches to customer-b, flushing pending updates applies the device-scoped consent to customer-b.
        Braze.currentUser.userId = "customer-b"
        Braze.currentUser.customUserAttributes.clear()
        kit.onUserIdentified(userB)
        Assert.assertEquals(false, Braze.currentUser.customUserAttributes["\$google_ad_personalization"])
        Mockito.`when`(MParticle.getInstance()!!.isDeviceBasedConsentEnabled()).thenReturn(false)
    }

    @Test
    fun testReturningUserReconcilesRemovedPurposeWithoutKitPreferencesMarker() {
        val kit = MockBrazeKit()
        val prefs = MockSharedPreferences()
        Mockito
            .`when`(kit.context.getSharedPreferences(Mockito.anyString(), Mockito.anyInt()))
            .thenReturn(prefs)

        val map = HashMap<String, String>()
        map["consentMappingSDK"] =
            "[{\\\"jsmap\\\":null,\\\"map\\\":\\\"Marketing\\\"," +
            "\\\"maptype\\\":\\\"ConsentPurposes\\\",\\\"value\\\":\\\"google_ad_personalization\\\"}]"
        kit.configuration =
            MockKitConfiguration.createKitConfiguration(
                JSONObject().put("as", JSONObject(map as Map<*, *>)),
            )
        kit.identityType = IdentityType.CustomerId

        val granted =
            ConsentState
                .builder()
                .addGDPRConsentState("Marketing", GDPRConsent.builder(true).build())
                .build()
        val removed = ConsentState.builder().build()

        // Simulate a Braze 43 upgrade or kit cleanup where kitPreferences has no synced consent marker for userA.
        val userA = MockUser(mapOf(IdentityType.CustomerId to "customer-a"), userId = 9603L)
        val userB = MockUser(mapOf(IdentityType.CustomerId to "customer-b"), userId = 9604L)
        Mockito.`when`(MParticle.getInstance()!!.Identity().currentUser).thenReturn(userB)
        Mockito.`when`(MParticle.getInstance()!!.isDeviceBasedConsentEnabled()).thenReturn(false)

        val manager =
            object : MockKitManagerImpl() {
                override fun reloadKits() {}
            }
        manager.providers[MParticle.ServiceProviders.APPBOY] = kit

        // While userB is active, Marketing is removed from inactive userA's ConsentState.
        manager.onConsentStateUpdated(granted, removed, userA.id)

        // Even if kitPreferences is cleared (e.g. onKitCleanup), userA returning still reconciles Braze to false.
        prefs.edit().clear().apply()
        Braze.currentUser.userId = "customer-b"
        Braze.currentUser.setCustomUserAttribute("\$google_ad_personalization", true)
        userA.setConsentState(removed)
        Mockito.`when`(MParticle.getInstance()!!.Identity().currentUser).thenReturn(userA)

        kit.onLoginCompleted(userA, null)
        Assert.assertEquals("customer-a", Braze.currentUser.userId)
        Assert.assertEquals(false, Braze.currentUser.customUserAttributes["\$google_ad_personalization"])

        // Pending removed purpose is cleared after reconciliation so later logins do not rewrite unrecorded purposes.
        Braze.currentUser.customUserAttributes.clear()
        kit.onLoginCompleted(userA, null)
        Assert.assertFalse(Braze.currentUser.customUserAttributes.containsKey("\$google_ad_personalization"))
    }

    @Test
    fun testSynthesizedReturningProfileRemovalDoesNotWriteUnderDeviceOverride() {
        val kit = MockBrazeKit()
        val prefs = MockSharedPreferences()
        Mockito
            .`when`(kit.context.getSharedPreferences(Mockito.anyString(), Mockito.anyInt()))
            .thenReturn(prefs)

        val map = HashMap<String, String>()
        map["consentMappingSDK"] =
            "[{\\\"jsmap\\\":null,\\\"map\\\":\\\"Marketing\\\"," +
            "\\\"maptype\\\":\\\"ConsentPurposes\\\",\\\"value\\\":\\\"google_ad_personalization\\\"}]"
        kit.configuration =
            MockKitConfiguration.createKitConfiguration(
                JSONObject().put("as", JSONObject(map as Map<*, *>)),
            )
        kit.identityType = IdentityType.CustomerId

        val granted =
            ConsentState
                .builder()
                .addGDPRConsentState("Marketing", GDPRConsent.builder(true).build())
                .build()
        val removed = ConsentState.builder().build()

        // User A is active while anonymous profile 9605 has Marketing removed in per-user mode.
        val userA = MockUser(mapOf(IdentityType.CustomerId to "customer-a"), userId = 9606L)
        val anonymousUser = MockUser(emptyMap(), userId = 9605L)
        anonymousUser.setConsentState(removed)
        Mockito.`when`(MParticle.getInstance()!!.Identity().currentUser).thenReturn(userA)
        val internal = Mockito.mock(MParticle.Internal::class.java)
        val configManager = Mockito.mock(ConfigManager::class.java)
        Mockito.`when`(MParticle.getInstance()!!.Internal()).thenReturn(internal)
        Mockito.`when`(internal.configManager).thenReturn(configManager)
        Mockito.`when`(MParticle.getInstance()!!.isDeviceBasedConsentEnabled()).thenReturn(false)
        Mockito.`when`(configManager.hasDeviceConsentOverride()).thenReturn(false)

        val manager =
            object : MockKitManagerImpl() {
                override fun reloadKits() {}
            }
        manager.providers[MParticle.ServiceProviders.APPBOY] = kit
        manager.onConsentStateUpdated(granted, removed, anonymousUser.id)

        // Now an unrelated device override is active while Braze still holds customer-a.
        // Anonymous profile 9605 returns: its synthesized per-profile removal must NOT overwrite customer-a.
        Mockito.`when`(configManager.hasDeviceConsentOverride()).thenReturn(true)
        Braze.currentUser.userId = "customer-a"
        Braze.currentUser.setCustomUserAttribute("\$google_ad_personalization", true)
        Mockito.`when`(MParticle.getInstance()!!.Identity().currentUser).thenReturn(anonymousUser)

        kit.onLogoutCompleted(anonymousUser, null)
        Assert.assertEquals(true, Braze.currentUser.customUserAttributes["\$google_ad_personalization"])
        Mockito.`when`(configManager.hasDeviceConsentOverride()).thenReturn(false)
    }

    @Test
    fun testConsentRemovalDisablingBrazeViaForwardingRulesReconcilesOnReenable() {
        val prefsByName = HashMap<String, MockSharedPreferences>()
        val appContext =
            object : Application() {
                override fun getApplicationContext(): Context = this

                override fun getSharedPreferences(
                    name: String,
                    mode: Int,
                ): SharedPreferences = prefsByName.getOrPut(name) { MockSharedPreferences() }

                override fun registerActivityLifecycleCallbacks(callback: ActivityLifecycleCallbacks) {
                    // do nothing
                }
            }

        val settings = HashMap<String, String>()
        settings[BrazeKit.APPBOY_KEY] = "test-api-key"
        settings["userIdentificationType"] = "CustomerId"
        settings["consentMappingSDK"] =
            "[{\\\"jsmap\\\":null,\\\"map\\\":\\\"Marketing\\\"," +
            "\\\"maptype\\\":\\\"ConsentPurposes\\\",\\\"value\\\":\\\"google_ad_personalization\\\"}]"

        val marketingHash = KitUtils.hashForFiltering("1Marketing")
        val analyticsHash = KitUtils.hashForFiltering("1Analytics")
        val crvf =
            JSONObject()
                .put("i", true)
                .put(
                    "v",
                    JSONArray()
                        .put(JSONObject().put("c", true).put("h", marketingHash))
                        .put(JSONObject().put("c", true).put("h", analyticsHash)),
                )
        val parsedConfig =
            MockKitConfiguration.createKitConfiguration(
                JSONObject()
                    .put("id", MParticle.ServiceProviders.APPBOY)
                    .put("as", JSONObject(settings as Map<*, *>))
                    .put("crvf", crvf),
            )

        val grantedMarketing =
            ConsentState
                .builder()
                .addGDPRConsentState("Marketing", GDPRConsent.builder(true).build())
                .build()
        val removed = ConsentState.builder().build()
        val grantedAnalytics =
            ConsentState
                .builder()
                .addGDPRConsentState("Analytics", GDPRConsent.builder(true).build())
                .build()

        val activeUser = MockUser(mapOf(IdentityType.CustomerId to "customer-fwd"), userId = 9610L)
        activeUser.setConsentState(grantedMarketing)
        Mockito.`when`(MParticle.getInstance()!!.Identity().currentUser).thenReturn(activeUser)
        val internal = Mockito.mock(MParticle.Internal::class.java)
        val configManager = Mockito.mock(ConfigManager::class.java)
        Mockito.`when`(MParticle.getInstance()!!.Internal()).thenReturn(internal)
        Mockito.`when`(internal.configManager).thenReturn(configManager)
        Mockito.`when`(MParticle.getInstance()!!.isDeviceBasedConsentEnabled()).thenReturn(false)
        Mockito.`when`(configManager.hasDeviceConsentOverride()).thenReturn(false)

        val manager =
            object : MockKitManagerImpl(appContext, Mockito.mock(ReportingManager::class.java), MockCoreCallbacks()) {
                override fun reloadKits() {
                    val user = MParticle.getInstance()?.Identity()?.currentUser
                    val shouldInclude = parsedConfig.shouldIncludeFromConsentRules(user)
                    val existing = providers[MParticle.ServiceProviders.APPBOY]
                    if (!shouldInclude) {
                        if (existing != null) {
                            existing.onKitDestroy()
                            existing.onKitCleanup()
                            providers.remove(MParticle.ServiceProviders.APPBOY)
                        }
                    } else if (existing == null) {
                        val freshKit = MockBrazeKit()
                        freshKit.kitManager = this
                        freshKit.configuration = parsedConfig
                        freshKit.onKitCreate(parsedConfig.settings, appContext)
                        providers[MParticle.ServiceProviders.APPBOY] = freshKit
                    }
                }
            }

        // Start Braze with Marketing granted: kit is enabled and syncs true to Braze.
        manager.reloadKits()
        Assert.assertTrue(manager.providers.containsKey(MParticle.ServiceProviders.APPBOY))
        Assert.assertEquals("customer-fwd", Braze.currentUser.userId)
        Assert.assertEquals(true, Braze.currentUser.customUserAttributes["\$google_ad_personalization"])

        // Removing Marketing disables Braze via forwarding rules and clears its kit preferences;
        // the active-user removal must stay persisted outside kit preferences.
        activeUser.setConsentState(removed)
        manager.onConsentStateUpdated(grantedMarketing, removed, activeUser.id)
        Assert.assertFalse(manager.providers.containsKey(MParticle.ServiceProviders.APPBOY))
        Assert.assertEquals(true, Braze.currentUser.customUserAttributes["\$google_ad_personalization"])
        Assert.assertTrue(
            KitManagerImpl.getPendingRemovedConsentPurposes(appContext, activeUser.id).contains("marketing"),
        )

        // Granting another allowed purpose (Analytics) re-enables Braze, which must reconcile
        // the removed Marketing purpose to false and then clear the pending removal.
        activeUser.setConsentState(grantedAnalytics)
        manager.onConsentStateUpdated(removed, grantedAnalytics, activeUser.id)
        Assert.assertTrue(manager.providers.containsKey(MParticle.ServiceProviders.APPBOY))
        Assert.assertEquals(false, Braze.currentUser.customUserAttributes["\$google_ad_personalization"])
        Assert.assertFalse(
            KitManagerImpl.getPendingRemovedConsentPurposes(appContext, activeUser.id).contains("marketing"),
        )
    }

    @Test
    fun testDeviceWideConsentRemovalDisablingBrazeViaForwardingRulesReconcilesOnAnonymousReenable() {
        val prefsByName = HashMap<String, MockSharedPreferences>()
        val appContext =
            object : Application() {
                override fun getApplicationContext(): Context = this

                override fun getSharedPreferences(
                    name: String,
                    mode: Int,
                ): SharedPreferences = prefsByName.getOrPut(name) { MockSharedPreferences() }

                override fun registerActivityLifecycleCallbacks(callback: ActivityLifecycleCallbacks) {
                    // do nothing
                }
            }

        val settings = HashMap<String, String>()
        settings[BrazeKit.APPBOY_KEY] = "test-api-key"
        settings["userIdentificationType"] = "CustomerId"
        settings["consentMappingSDK"] =
            "[{\\\"jsmap\\\":null,\\\"map\\\":\\\"Marketing\\\"," +
            "\\\"maptype\\\":\\\"ConsentPurposes\\\",\\\"value\\\":\\\"google_ad_personalization\\\"}]"

        val marketingHash = KitUtils.hashForFiltering("1Marketing")
        val analyticsHash = KitUtils.hashForFiltering("1Analytics")
        val crvf =
            JSONObject()
                .put("i", true)
                .put(
                    "v",
                    JSONArray()
                        .put(JSONObject().put("c", true).put("h", marketingHash))
                        .put(JSONObject().put("c", true).put("h", analyticsHash)),
                )
        val parsedConfig =
            MockKitConfiguration.createKitConfiguration(
                JSONObject()
                    .put("id", MParticle.ServiceProviders.APPBOY)
                    .put("as", JSONObject(settings as Map<*, *>))
                    .put("crvf", crvf),
            )

        val grantedMarketing =
            ConsentState
                .builder()
                .addGDPRConsentState("Marketing", GDPRConsent.builder(true).build())
                .build()
        val removed = ConsentState.builder().build()
        val grantedAnalytics =
            ConsentState
                .builder()
                .addGDPRConsentState("Analytics", GDPRConsent.builder(true).build())
                .build()

        val anonymousUser = MockUser(emptyMap(), userId = 9611L)
        anonymousUser.setConsentState(grantedMarketing)
        Braze.currentUser.userId = "previous-identified"
        Braze.currentUser.setCustomUserAttribute("\$google_ad_personalization", true)
        Mockito.`when`(MParticle.getInstance()!!.Identity().currentUser).thenReturn(anonymousUser)
        val internal = Mockito.mock(MParticle.Internal::class.java)
        val configManager = Mockito.mock(ConfigManager::class.java)
        Mockito.`when`(MParticle.getInstance()!!.Internal()).thenReturn(internal)
        Mockito.`when`(internal.configManager).thenReturn(configManager)
        Mockito.`when`(MParticle.getInstance()!!.isDeviceBasedConsentEnabled()).thenReturn(true)
        Mockito.`when`(configManager.hasDeviceConsentOverride()).thenReturn(false)

        val manager =
            object : MockKitManagerImpl(appContext, Mockito.mock(ReportingManager::class.java), MockCoreCallbacks()) {
                override fun reloadKits() {
                    val user = MParticle.getInstance()?.Identity()?.currentUser
                    val shouldInclude = parsedConfig.shouldIncludeFromConsentRules(user)
                    val existing = providers[MParticle.ServiceProviders.APPBOY]
                    if (!shouldInclude) {
                        if (existing != null) {
                            existing.onKitDestroy()
                            existing.onKitCleanup()
                            providers.remove(MParticle.ServiceProviders.APPBOY)
                        }
                    } else if (existing == null) {
                        val freshKit = MockBrazeKit()
                        freshKit.kitManager = this
                        freshKit.configuration = parsedConfig
                        freshKit.onKitCreate(parsedConfig.settings, appContext)
                        providers[MParticle.ServiceProviders.APPBOY] = freshKit
                    }
                }
            }

        manager.reloadKits()
        Assert.assertTrue(manager.providers.containsKey(MParticle.ServiceProviders.APPBOY))

        anonymousUser.setConsentState(removed)
        manager.onConsentStateUpdated(grantedMarketing, removed, anonymousUser.id)
        Assert.assertFalse(manager.providers.containsKey(MParticle.ServiceProviders.APPBOY))
        Assert.assertTrue(
            KitManagerImpl.getPendingRemovedDeviceConsentPurposes(appContext).contains("marketing"),
        )

        anonymousUser.setConsentState(grantedAnalytics)
        manager.onConsentStateUpdated(removed, grantedAnalytics, anonymousUser.id)
        Assert.assertTrue(manager.providers.containsKey(MParticle.ServiceProviders.APPBOY))
        Assert.assertEquals(false, Braze.currentUser.customUserAttributes["\$google_ad_personalization"])
        Assert.assertFalse(
            KitManagerImpl.getPendingRemovedDeviceConsentPurposes(appContext).contains("marketing"),
        )
        Mockito.`when`(MParticle.getInstance()!!.isDeviceBasedConsentEnabled()).thenReturn(false)
    }

    @Test
    fun testOnSetAllUserAttributesUpgradeAppliesStoredUnsubscribesToSubscribedProfile() {
        val kit = MockBrazeKit()
        val prefs = MockSharedPreferences()
        prefs.edit().putBoolean("appboy::has_synced_attributes", true).apply()
        Mockito
            .`when`(kit.context.getSharedPreferences(Mockito.anyString(), Mockito.anyInt()))
            .thenReturn(prefs)

        val currentAccount = MockUser(emptyMap(), userId = 6007L)
        Mockito.`when`(MParticle.getInstance()!!.Identity().currentUser).thenReturn(currentAccount)

        Braze.currentUser.setEmailNotificationSubscriptionType(NotificationSubscriptionType.OPTED_IN)
        Braze.currentUser.setPushNotificationSubscriptionType(NotificationSubscriptionType.SUBSCRIBED)

        kit.onSetAllUserAttributes(
            mutableMapOf(
                "tier" to "gold",
                "email_subscribe" to "unsubscribed",
                "push_subscribe" to "unsubscribed",
            ),
            mutableMapOf(),
        )

        Assert.assertEquals("gold", Braze.currentUser.customUserAttributes["tier"])
        Assert.assertEquals(
            NotificationSubscriptionType.UNSUBSCRIBED,
            Braze.currentUser.emailNotificationSubscriptionType,
        )
        Assert.assertEquals(
            NotificationSubscriptionType.UNSUBSCRIBED,
            Braze.currentUser.pushNotificationSubscriptionType,
        )
        Assert.assertTrue(prefs.getBoolean("appboy::has_synced_attributes::6007", false))
    }

    @Test
    fun testRetainedAttributeReplayOnUpgradeAppliesUnsubscribesAndSkipsOptIns() {
        val kit = MockBrazeKit()
        val prefs = MockSharedPreferences()
        prefs.edit().putBoolean("appboy::has_synced_attributes", true).apply()
        Mockito
            .`when`(kit.context.getSharedPreferences(Mockito.anyString(), Mockito.anyInt()))
            .thenReturn(prefs)

        val currentAccount = MockUser(emptyMap(), userId = 6008L)
        Mockito.`when`(MParticle.getInstance()!!.Identity().currentUser).thenReturn(currentAccount)

        Braze.currentUser.setEmailNotificationSubscriptionType(NotificationSubscriptionType.OPTED_IN)
        Braze.currentUser.setPushNotificationSubscriptionType(NotificationSubscriptionType.UNSUBSCRIBED)

        Braze.failCurrentUserLookup = true
        try {
            kit.onSetAllUserAttributes(
                mutableMapOf(
                    "tier" to "recovered",
                    "email_subscribe" to "unsubscribed",
                    "push_subscribe" to "opted_in",
                ),
                mutableMapOf(),
            )
            Assert.assertFalse(prefs.getBoolean("appboy::has_synced_attributes::6008", false))
            Assert.assertEquals(
                NotificationSubscriptionType.OPTED_IN,
                Braze.currentUser.emailNotificationSubscriptionType,
            )
        } finally {
            Braze.failCurrentUserLookup = false
        }

        kit.onUserIdentified(currentAccount)
        Assert.assertEquals("recovered", Braze.currentUser.customUserAttributes["tier"])
        Assert.assertEquals(
            NotificationSubscriptionType.UNSUBSCRIBED,
            Braze.currentUser.emailNotificationSubscriptionType,
        )
        Assert.assertEquals(
            NotificationSubscriptionType.UNSUBSCRIBED,
            Braze.currentUser.pushNotificationSubscriptionType,
        )
        Assert.assertTrue(prefs.getBoolean("appboy::has_synced_attributes::6008", false))
    }

    @Test
    fun testClearedDeviceOverrideRemovalDoesNotForceDenialWhenAnonymousUserEnablesKit() {
        val prefsByName = HashMap<String, MockSharedPreferences>()
        val appContext =
            object : Application() {
                override fun getApplicationContext(): Context = this

                override fun getSharedPreferences(
                    name: String,
                    mode: Int,
                ): SharedPreferences = prefsByName.getOrPut(name) { MockSharedPreferences() }

                override fun registerActivityLifecycleCallbacks(callback: ActivityLifecycleCallbacks) {
                    // do nothing
                }
            }

        val settings = HashMap<String, String>()
        settings[BrazeKit.APPBOY_KEY] = "test-api-key"
        settings["userIdentificationType"] = "CustomerId"
        settings["consentMappingSDK"] =
            "[{\\\"jsmap\\\":null,\\\"map\\\":\\\"Marketing\\\"," +
            "\\\"maptype\\\":\\\"ConsentPurposes\\\",\\\"value\\\":\\\"google_ad_personalization\\\"}]"

        val marketingHash = KitUtils.hashForFiltering("1Marketing")
        val analyticsHash = KitUtils.hashForFiltering("1Analytics")
        val crvf =
            JSONObject()
                .put("i", true)
                .put(
                    "v",
                    JSONArray()
                        .put(JSONObject().put("c", true).put("h", marketingHash))
                        .put(JSONObject().put("c", true).put("h", analyticsHash)),
                )
        val parsedConfig =
            MockKitConfiguration.createKitConfiguration(
                JSONObject()
                    .put("id", MParticle.ServiceProviders.APPBOY)
                    .put("as", JSONObject(settings as Map<*, *>))
                    .put("crvf", crvf),
            )

        val grantedMarketing =
            ConsentState
                .builder()
                .addGDPRConsentState("Marketing", GDPRConsent.builder(true).build())
                .build()
        val removed = ConsentState.builder().build()
        val grantedAnalytics =
            ConsentState
                .builder()
                .addGDPRConsentState("Analytics", GDPRConsent.builder(true).build())
                .build()

        val identifiedUser =
            MockUser(
                mapOf(MParticle.IdentityType.CustomerId to "identified-user"),
                userId = 9620L,
            )
        identifiedUser.setConsentState(grantedMarketing)
        val anonymousUser = MockUser(emptyMap(), userId = 9621L)
        anonymousUser.setConsentState(removed)

        Braze.currentUser.userId = "identified-user"
        Braze.currentUser.setCustomUserAttribute("\$google_ad_personalization", true)

        Mockito.`when`(MParticle.getInstance()!!.Identity().currentUser).thenReturn(identifiedUser)
        val internal = Mockito.mock(MParticle.Internal::class.java)
        val configManager = Mockito.mock(ConfigManager::class.java)
        Mockito.`when`(MParticle.getInstance()!!.Internal()).thenReturn(internal)
        Mockito.`when`(internal.configManager).thenReturn(configManager)
        Mockito.`when`(MParticle.getInstance()!!.isDeviceBasedConsentEnabled()).thenReturn(false)
        Mockito.`when`(configManager.hasDeviceConsentOverride()).thenReturn(false)

        val manager =
            object : MockKitManagerImpl(appContext, Mockito.mock(ReportingManager::class.java), MockCoreCallbacks()) {
                override fun reloadKits() {
                    val user = MParticle.getInstance()?.Identity()?.currentUser
                    val shouldInclude = parsedConfig.shouldIncludeFromConsentRules(user)
                    val existing = providers[MParticle.ServiceProviders.APPBOY]
                    if (!shouldInclude) {
                        if (existing != null) {
                            existing.onKitDestroy()
                            existing.onKitCleanup()
                            providers.remove(MParticle.ServiceProviders.APPBOY)
                        }
                    } else if (existing == null) {
                        val freshKit = MockBrazeKit()
                        freshKit.kitManager = this
                        freshKit.configuration = parsedConfig
                        freshKit.onKitCreate(parsedConfig.settings, appContext)
                        providers[MParticle.ServiceProviders.APPBOY] = freshKit
                    }
                }
            }

        manager.reloadKits()
        Assert.assertTrue(manager.providers.containsKey(MParticle.ServiceProviders.APPBOY))

        // Remove Marketing through a device override so forwarding rules disable Braze.
        Mockito.`when`(configManager.hasDeviceConsentOverride()).thenReturn(true)
        identifiedUser.setConsentState(removed)
        manager.onConsentStateUpdated(grantedMarketing, removed, identifiedUser.id)
        Assert.assertFalse(manager.providers.containsKey(MParticle.ServiceProviders.APPBOY))
        Assert.assertTrue(
            KitManagerImpl.getPendingRemovedDeviceConsentPurposes(appContext).contains("marketing"),
        )

        // Clear the device override to restore the identified user's saved Marketing grant.
        Mockito.`when`(configManager.hasDeviceConsentOverride()).thenReturn(false)
        identifiedUser.setConsentState(grantedMarketing)
        manager.onConsentStateUpdated(removed, grantedMarketing, identifiedUser.id)
        Assert.assertTrue(manager.providers.containsKey(MParticle.ServiceProviders.APPBOY))
        Assert.assertEquals(true, Braze.currentUser.customUserAttributes["\$google_ad_personalization"])
        Assert.assertFalse(
            KitManagerImpl.getPendingRemovedDeviceConsentPurposes(appContext).contains("marketing"),
        )

        // Switch to an anonymous user (Braze stays on identified-user), disable Braze, then re-enable via Analytics.
        Mockito.`when`(MParticle.getInstance()!!.Identity().currentUser).thenReturn(anonymousUser)
        manager.reloadKits()
        Assert.assertFalse(manager.providers.containsKey(MParticle.ServiceProviders.APPBOY))

        anonymousUser.setConsentState(grantedAnalytics)
        manager.onConsentStateUpdated(removed, grantedAnalytics, anonymousUser.id)
        Assert.assertTrue(manager.providers.containsKey(MParticle.ServiceProviders.APPBOY))
        Assert.assertEquals(true, Braze.currentUser.customUserAttributes["\$google_ad_personalization"])
        Assert.assertFalse(
            KitManagerImpl.getPendingRemovedDeviceConsentPurposes(appContext).contains("marketing"),
        )
    }

    @Test
    fun testProfileScopedGrantAcknowledgesExistingPendingDeviceRemoval() {
        val prefsByName = HashMap<String, MockSharedPreferences>()
        val appContext =
            object : Application() {
                override fun getApplicationContext(): Context = this

                override fun getSharedPreferences(
                    name: String,
                    mode: Int,
                ): SharedPreferences = prefsByName.getOrPut(name) { MockSharedPreferences() }

                override fun registerActivityLifecycleCallbacks(callback: ActivityLifecycleCallbacks) {
                    // do nothing
                }
            }

        val settings = HashMap<String, String>()
        settings[BrazeKit.APPBOY_KEY] = "test-api-key"
        settings["userIdentificationType"] = "CustomerId"
        settings["consentMappingSDK"] =
            "[{\\\"jsmap\\\":null,\\\"map\\\":\\\"Marketing\\\"," +
            "\\\"maptype\\\":\\\"ConsentPurposes\\\",\\\"value\\\":\\\"google_ad_personalization\\\"}]"

        val grantedMarketing =
            ConsentState
                .builder()
                .addGDPRConsentState("Marketing", GDPRConsent.builder(true).build())
                .build()
        val removed = ConsentState.builder().build()

        val identifiedUser =
            MockUser(
                mapOf(MParticle.IdentityType.CustomerId to "identified-user"),
                userId = 9622L,
            )
        identifiedUser.setConsentState(grantedMarketing)
        Braze.currentUser.userId = "identified-user"

        Mockito.`when`(MParticle.getInstance()!!.Identity().currentUser).thenReturn(identifiedUser)
        val internal = Mockito.mock(MParticle.Internal::class.java)
        val configManager = Mockito.mock(ConfigManager::class.java)
        Mockito.`when`(MParticle.getInstance()!!.Internal()).thenReturn(internal)
        Mockito.`when`(internal.configManager).thenReturn(configManager)
        Mockito.`when`(MParticle.getInstance()!!.isDeviceBasedConsentEnabled()).thenReturn(false)

        val manager =
            object : MockKitManagerImpl(appContext, Mockito.mock(ReportingManager::class.java), MockCoreCallbacks()) {
                override fun reloadKits() {}
            }

        // Seed a pending device removal (as if persisted before override clear).
        Mockito.`when`(configManager.hasDeviceConsentOverride()).thenReturn(true)
        manager.onConsentStateUpdated(grantedMarketing, removed, identifiedUser.id)
        Assert.assertTrue(
            KitManagerImpl.getPendingRemovedDeviceConsentPurposes(appContext).contains("marketing"),
        )

        // Profile-scoped kit startup with Marketing granted must acknowledge the device removal record.
        Mockito.`when`(configManager.hasDeviceConsentOverride()).thenReturn(false)
        val kit = MockBrazeKit()
        kit.kitManager = manager
        kit.configuration =
            MockKitConfiguration.createKitConfiguration(
                JSONObject()
                    .put("id", MParticle.ServiceProviders.APPBOY)
                    .put("as", JSONObject(settings as Map<*, *>)),
            )
        kit.onKitCreate(settings, appContext)

        Assert.assertEquals(true, Braze.currentUser.customUserAttributes["\$google_ad_personalization"])
        Assert.assertFalse(
            KitManagerImpl.getPendingRemovedDeviceConsentPurposes(appContext).contains("marketing"),
        )
    }
}
