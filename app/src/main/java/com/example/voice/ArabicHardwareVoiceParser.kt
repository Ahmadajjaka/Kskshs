package com.example.voice

import com.example.data.local.*
import com.example.domain.model.CurrencyCode
import com.example.domain.model.CurrencyUtils
import com.example.domain.model.ExpenseEntryType
import com.example.domain.model.PaymentMethod
import com.example.imports.CatalogBulkImportEngine
import java.util.Locale

/**
 * 100% offline Arabic & Syrian hardware-dialect natural language parser backed directly by SQLite dictionaries.
 */
object ArabicHardwareVoiceParser {

    private val numberWords = mapOf(
        "صفر" to 0.0,
        "واحد" to 1.0, "وحده" to 1.0, "حبه" to 1.0,
        "اتنين" to 2.0, "اثنين" to 2.0, "تنين" to 2.0, "زوج" to 2.0, "جوز" to 2.0,
        "تلاته" to 3.0, "ثلاثه" to 3.0, "تلات" to 3.0, "ثلاث" to 3.0,
        "اربعه" to 4.0, "اربع" to 4.0,
        "خمسه" to 5.0, "خمس" to 5.0,
        "سته" to 6.0, "ست" to 6.0,
        "سبعه" to 7.0, "سبع" to 7.0,
        "تمانيه" to 8.0, "ثمانيه" to 8.0, "تمان" to 8.0,
        "تسعه" to 9.0, "تسع" to 9.0,
        "عشره" to 10.0, "عشر" to 10.0,
        "حدعش" to 11.0, "احد عشر" to 11.0,
        "اتنعش" to 12.0, "اثنا عشر" to 12.0,
        "خمستعش" to 15.0, "خمسه عشر" to 15.0,
        "عشرين" to 20.0,
        "خمسه وعشرين" to 25.0,
        "تلاتين" to 30.0, "ثلاثين" to 30.0,
        "اربعين" to 40.0,
        "خمسين" to 50.0,
        "ستين" to 60.0,
        "سبعين" to 70.0,
        "تمانين" to 80.0, "ثمانين" to 80.0,
        "تسعين" to 90.0,
        "ميه" to 100.0, "مائه" to 100.0, "مية" to 100.0,
        "ميتين" to 200.0,
        "خمسميه" to 500.0,
        "الف" to 1000.0,
        "نص" to 0.5, "نصف" to 0.5,
        "ربع" to 0.25
    )

    private val synonymTokens = mapOf(
        "مفكات" to "مفك",
        "براغي" to "برغي",
        "مسامير" to "مسمار",
        "مفاتيح" to "مفتاح",
        "حنفيات" to "حنفيه",
        "صمامات" to "صمام",
        "اسلاك" to "سلك",
        "شريط" to "شريط",
        "اشرطه" to "شريط",
        "لاصق" to "لاصق",
        "غراء" to "لاصق",
        "لمبات" to "لمبه",
        "لمبه" to "مصباح",
        "انابيب" to "انبوب",
        "بواري" to "انبوب",
        "بوري" to "انبوب",
        "دهانات" to "دهان",
        "بويا" to "دهان",
        "قفل" to "قفل",
        "اقفال" to "قفل",
        "سكينه" to "سكين",
        "شاكوش" to "مطرقه",
        "زراديه" to "كماشه",
        "بنسه" to "كماشه"
    )

    fun parse(
        context: VoiceScreenContext,
        rawTranscript: String,
        products: List<ProductEntity>,
        categories: List<CategoryEntity>,
        customers: List<CustomerEntity>,
        suppliers: List<SupplierEntity>,
        defaultCurrency: CurrencyCode = CurrencyCode.USD,
        nowMillis: Long = System.currentTimeMillis()
    ): VoiceParsedAction {
        val text = normalizeSpokenNumbers(rawTranscript.trim())
        return when (context) {
            VoiceScreenContext.POS -> parsePosOrder(text, products, customers, defaultCurrency)
            VoiceScreenContext.PURCHASE -> parsePurchaseOrder(text, products, suppliers, defaultCurrency)
            VoiceScreenContext.PRODUCT_EDITOR -> parseProductDraft(text, categories, suppliers)
            VoiceScreenContext.CATEGORY_MANAGER -> parseCategoryCommand(text, products, categories)
            VoiceScreenContext.INVENTORY -> parseInventoryCommand(text, products)
            VoiceScreenContext.PARTIES -> parsePartyCommand(text, customers, suppliers)
            VoiceScreenContext.EXPENSES -> parseExpenseCommand(text, defaultCurrency, nowMillis)
        }
    }

    fun normalizeSpokenNumbers(raw: String): String {
        var out = CatalogBulkImportEngine.normalizeDigits(raw)
        // Replace compound phrases first
        numberWords.entries.sortedByDescending { it.key.length }.forEach { (word, num) ->
            val regex = Regex("""(?<=^|\s)${Regex.escape(word)}(?=\s|$)""")
            val replacement = if (num % 1.0 == 0.0) num.toLong().toString() else num.toString()
            out = regex.replace(out, replacement)
        }
        return out
    }

    private fun parsePosOrder(
        text: String,
        products: List<ProductEntity>,
        customers: List<CustomerEntity>,
        defaultCurrency: CurrencyCode
    ): VoiceParsedAction.PosOrderAction {
        val norm = CatalogBulkImportEngine.normalizeArabicKey(text)
        val currency = detectCurrency(norm, defaultCurrency)
        val paymentMethod = when {
            norm.contains("اجل") || norm.contains("دين") || norm.contains("علي الحساب") -> PaymentMethod.DEBT
            norm.contains("جزئي") -> PaymentMethod.PARTIAL
            else -> PaymentMethod.CASH
        }

        val (customerMatch, spokenCustName) = extractCustomer(text, customers)
        val segments = splitOrderSegments(text)
        val matchedLines = mutableListOf<VoiceMatchedOrderLine>()
        val warnings = mutableListOf<String>()

        for (seg in segments) {
            val line = matchSegmentToProduct(seg, products)
            if (line != null) {
                matchedLines.add(line)
            } else {
                val cleaned = CatalogBulkImportEngine.normalizeArabicKey(seg)
                if (cleaned.length >= 2 &&
                    !cleaned.startsWith("للزبون") &&
                    !cleaned.startsWith("زبون") &&
                    cleaned != "نقدي" &&
                    cleaned != "اجل" &&
                    cleaned != "دين"
                ) {
                    warnings.add("لم يُطابق الصنف: \"$seg\"")
                }
            }
        }

        val summary = if (matchedLines.isEmpty()) {
            "لم يُعثر على أصناف مطابقة في المخزون — يمكنك تعديل النص أو استخدام البحث."
        } else {
            val itemsText = matchedLines.joinToString("، ") { "${it.quantity.formatQty()} ${it.unit} ${it.product.name}" }
            val custText = customerMatch?.name ?: spokenCustName.ifBlank { "زبون نقدي" }
            "طلب بيع ($custText • ${paymentMethod.labelAr}): $itemsText"
        }

        return VoiceParsedAction.PosOrderAction(
            lines = matchedLines,
            customer = customerMatch,
            spokenCustomerName = spokenCustName,
            paymentMethod = paymentMethod,
            currency = currency,
            searchFallbackQuery = if (matchedLines.isEmpty()) text else "",
            summaryAr = summary,
            warnings = warnings
        )
    }

    private fun parsePurchaseOrder(
        text: String,
        products: List<ProductEntity>,
        suppliers: List<SupplierEntity>,
        defaultCurrency: CurrencyCode
    ): VoiceParsedAction.PurchaseOrderAction {
        val norm = CatalogBulkImportEngine.normalizeArabicKey(text)
        val currency = detectCurrency(norm, defaultCurrency)
        val paymentMethod = if (norm.contains("اجل") || norm.contains("دين")) PaymentMethod.DEBT else PaymentMethod.CASH

        val (supplierMatch, spokenSupName) = extractSupplier(text, suppliers)
        val globalPrice = extractLabeledNumber(norm, listOf("بسعر", "سعر الشراء", "التكلفه", "سعر"))
        val segments = splitOrderSegments(text)
        val matchedLines = mutableListOf<VoiceMatchedOrderLine>()
        val warnings = mutableListOf<String>()

        for (seg in segments) {
            val line = matchSegmentToProduct(seg, products)
            if (line != null) {
                val segPrice = extractLabeledNumber(
                    CatalogBulkImportEngine.normalizeArabicKey(seg),
                    listOf("بسعر", "سعر الشراء", "سعر")
                ) ?: globalPrice
                matchedLines.add(line.copy(customUnitPrice = segPrice))
            } else if (seg.trim().length >= 3) {
                val segNorm = CatalogBulkImportEngine.normalizeArabicKey(seg)
                if (!segNorm.startsWith("من المورد") && !segNorm.startsWith("مورد") && !segNorm.startsWith("بسعر")) {
                    warnings.add("لم يُطابق الصنف: \"$seg\"")
                }
            }
        }

        val supText = supplierMatch?.name ?: spokenSupName.ifBlank { "مورد نقدي" }
        val summary = if (matchedLines.isEmpty()) {
            "لم يُطابق صنف في فاتورة الشراء — راجع النص المعدّل."
        } else {
            val itemsText = matchedLines.joinToString("، ") {
                val p = it.customUnitPrice?.let { pr -> " بسعر $pr" } ?: ""
                "${it.quantity.formatQty()} ${it.unit} ${it.product.name}$p"
            }
            "شراء من ($supText): $itemsText"
        }

        return VoiceParsedAction.PurchaseOrderAction(
            lines = matchedLines,
            supplier = supplierMatch,
            spokenSupplierName = spokenSupName,
            currency = currency,
            paymentMethod = paymentMethod,
            summaryAr = summary,
            warnings = warnings
        )
    }

    private fun parseProductDraft(
        text: String,
        categories: List<CategoryEntity>,
        suppliers: List<SupplierEntity>
    ): VoiceParsedAction.ProductDraftAction {
        val norm = CatalogBulkImportEngine.normalizeArabicKey(text)

        val purchasePrice = extractLabeledNumber(norm, listOf("سعر الشراء", "شراء", "التكلفه", "كلفه"))
        val retailPrice = extractLabeledNumber(norm, listOf("سعر المبيع مفرق", "سعر البيع مفرق", "سعر المفرق", "سعر البيع", "مفرق"))
        val wholesalePrice = extractLabeledNumber(norm, listOf("سعر البيع جمله", "سعر الجمله", "جمله"))
        val quantity = extractLabeledNumber(norm, listOf("الكميه", "كميه", "الرصيد", "رصيد", "عدد"))
        val minStock = extractLabeledNumber(norm, listOf("الحد الادني", "حد التنبيه"))
        val sku = extractLabeledToken(norm, listOf("رمز الصنف", "رمز", "كود", "sku"))
        val barcode = extractLabeledToken(norm, listOf("الباركود", "باركود"))

        val catToken = extractLabeledPhrase(
            norm,
            listOf("تصنيف", "التصنيف", "فئه", "الفئه"),
            stopKeywords = listOf("وحده", "الوحدة", "سعر", "كميه", "الكميه", "مورد", "المورد", "ملاحظه", "ملاحظات", "رمز", "باركود")
        )
        val resolvedCat = if (catToken.isNotBlank()) {
            CatalogBulkImportEngine.resolveCategoryIdAndName(catToken, categories)
        } else {
            categories.firstOrNull { norm.contains(CatalogBulkImportEngine.normalizeArabicKey(it.name)) }?.let {
                it.id to it.name
            } ?: (null to "")
        }

        val unitToken = extractLabeledToken(norm, listOf("وحده", "الوحدة"))
        val detectedUnit = if (unitToken.isNotBlank()) {
            CatalogBulkImportEngine.normalizeUnit(unitToken)
        } else {
            CatalogBulkImportEngine.supportedUnits.firstOrNull { norm.contains(CatalogBulkImportEngine.normalizeArabicKey(it)) } ?: ""
        }

        val rawName = extractLabeledPhrase(
            text,
            listOf("اسم الصنف", "اسم المادة", "اسمه", "اسم", "صنف جديد", "منتج جديد"),
            stopKeywords = listOf("تصنيف", "التصنيف", "فئة", "الفئة", "وحدة", "الوحدة", "سعر", "كمية", "الكمية", "باركود", "رمز", "SKU", "المورد", "ملاحظات")
        ).ifBlank {
            // Fallback: strip field keywords & trailing numbers from start of phrase
            text.replace(Regex("""^(صنف جديد|اضف صنف|إضافة صنف|اضافه صنف)\s*"""), "")
                .split(Regex("""\s+(تصنيف|التصنيف|فئة|الفئة|وحدة|الوحدة|سعر|كمية|الكمية|باركود|رمز)\s+"""))
                .firstOrNull()
                ?.trim()
                .orEmpty()
        }

        val (_, spokenSup) = extractSupplier(text, suppliers)
        val notes = extractLabeledPhrase(text, listOf("ملاحظة", "ملاحظات"), emptyList())

        val summary = buildString {
            append("مسودة صنف: ${rawName.ifBlank { "بدون اسم" }}")
            if (resolvedCat.second.isNotBlank()) append(" • ${resolvedCat.second}")
            if (detectedUnit.isNotBlank()) append(" • $detectedUnit")
            if (purchasePrice != null) append(" • شراء $purchasePrice")
            if (retailPrice != null) append(" • مفرق $retailPrice")
            if (quantity != null) append(" • كمية ${quantity.formatQty()}")
        }

        val warnings = mutableListOf<String>()
        if (rawName.isBlank()) warnings.add("يرجى التأكد من اسم الصنف قبل الحفظ")

        return VoiceParsedAction.ProductDraftAction(
            name = rawName,
            sku = sku,
            barcode = barcode,
            categoryId = resolvedCat.first,
            categoryName = resolvedCat.second,
            unit = detectedUnit,
            purchasePrice = purchasePrice,
            retailPrice = retailPrice,
            wholesalePrice = wholesalePrice,
            quantity = quantity,
            minStock = minStock,
            supplierName = spokenSup,
            notes = notes,
            summaryAr = summary,
            warnings = warnings
        )
    }

    private fun parseCategoryCommand(
        text: String,
        products: List<ProductEntity>,
        categories: List<CategoryEntity>
    ): VoiceParsedAction.CategoryAction {
        val norm = CatalogBulkImportEngine.normalizeArabicKey(text)

        // 1. Move product to category: "انقل X إلى تصنيف Y"
        if (norm.contains("انقل") || norm.contains("نقل") || norm.contains("حول")) {
            val targetCat = categories.maxByOrNull { cat ->
                val catKey = CatalogBulkImportEngine.normalizeArabicKey(cat.name)
                if (norm.contains(catKey)) catKey.length else -1
            }?.takeIf { norm.contains(CatalogBulkImportEngine.normalizeArabicKey(it.name)) }

            val productSlice = text
                .replace(Regex("""^(?:انقل|نقل|حوّل|حول)\s+"""), "")
                .split(Regex("""\s+(?:إلى|الى|لتصنيف|للفئة|لـ)\s+"""))
                .firstOrNull()
                ?.trim()
                .orEmpty()
            val matchedProd = findBestProductMatch(productSlice.ifBlank { text }, products)?.first
            if (matchedProd != null && targetCat != null) {
                return VoiceParsedAction.CategoryAction(
                    command = VoiceParsedAction.CategoryCommand.MoveProduct(matchedProd, targetCat),
                    summaryAr = "نقل الصنف (${matchedProd.name}) إلى تصنيف (${targetCat.name})"
                )
            }
            return VoiceParsedAction.CategoryAction(
                command = null,
                summaryAr = "تعذّر تحديد الصنف أو التصنيف المستهدف للنقل.",
                warnings = listOf("اذكر اسم الصنف الموجود متبوعاً بـ (إلى تصنيف ...)")
            )
        }

        // 2. Rename category: "غير اسم فئة X إلى Y" / "عدل اسم تصنيف X إلى Y"
        if (norm.contains("غير اسم") || norm.contains("عدل اسم") || norm.contains("تعديل اسم") || norm.contains("تغيير اسم") || norm.contains("اعد تسميه")) {
            val matchedCat = categories.firstOrNull { norm.contains(CatalogBulkImportEngine.normalizeArabicKey(it.name)) }
            val newName = text.split(Regex("""\s+(إلى|الى|لـ)\s+""")).lastOrNull()?.trim().orEmpty()
            if (matchedCat != null && newName.isNotBlank() && CatalogBulkImportEngine.normalizeArabicKey(newName) != CatalogBulkImportEngine.normalizeArabicKey(matchedCat.name)) {
                return VoiceParsedAction.CategoryAction(
                    command = VoiceParsedAction.CategoryCommand.RenameCategory(matchedCat, newName),
                    summaryAr = "تعديل اسم الفئة (${matchedCat.name}) إلى ($newName)"
                )
            }
        }

        // 3. Create new category: "أنشئ تصنيف X" / "فئة جديدة X"
        val newCatName = extractLabeledPhrase(
            text,
            listOf("انشئ تصنيف", "أنشئ تصنيف", "انشئ فئة", "أنشئ فئة", "تصنيف جديد", "فئة جديدة", "اضف فئة", "أضف تصنيف"),
            emptyList()
        ).ifBlank { text }
            .trim()

        if (newCatName.isNotBlank()) {
            return VoiceParsedAction.CategoryAction(
                command = VoiceParsedAction.CategoryCommand.CreateCategory(newCatName),
                summaryAr = "إنشاء تصنيف جديد: $newCatName"
            )
        }

        return VoiceParsedAction.CategoryAction(
            command = null,
            summaryAr = "لم يتم التعرف على أمر التصنيف",
            warnings = listOf("مثال: أنشئ تصنيف عدد يدوية")
        )
    }

    private fun parseInventoryCommand(
        text: String,
        products: List<ProductEntity>
    ): VoiceParsedAction.InventoryAction {
        val norm = CatalogBulkImportEngine.normalizeArabicKey(text)
        val strippedForProduct = norm
            .replace(Regex("""^(?:تعديل|غير|عدل|جرد|تحديث|ابحث عن|بحث عن|بحث)\s+"""), "")
            .replace(Regex("""(?:^|\s)(?:كميه|الكميه|مخزون|سعر الشراء|سعر المبيع|سعر مفرق|المفرق|سعر|تكلفه)(?=\s|$)"""), " ")
            .replace(Regex("""\s+(?:إلى|الى|الي|لـ)\s+\d+(?:\.\d+)?.*$"""), "")
            .replace(Regex("""(?:^|\s)\d+(?:\.\d+)?(?=\s|$)"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
        val matchedProd = findBestProductMatch(strippedForProduct.ifBlank { text }, products)?.first
            ?: findBestProductMatch(text, products)?.first

        val newQty = extractLabeledNumber(norm, listOf("تعديل كميه", "كميه الي", "الكميه", "كميه", "خليها", "اجعل الكميه"))
            ?: if (norm.contains("كميه") || norm.contains("مخزون") || norm.contains("جرد")) {
                extractLastNumber(norm)
            } else null

        val newRetail = extractLabeledNumber(norm, listOf("تعديل سعر", "سعر المبيع", "سعر مفرق", "المفرق", "سعر الي", "سعر"))
        val newPurchase = extractLabeledNumber(norm, listOf("سعر الشراء", "تكلفه"))

        val isEdit = matchedProd != null && (newQty != null || newRetail != null || newPurchase != null)
        return if (isEdit) {
            val desc = buildList {
                if (newQty != null) add("الكمية إلى ${newQty.formatQty()}")
                if (newRetail != null) add("سعر المفرق إلى $newRetail$")
                if (newPurchase != null) add("سعر الشراء إلى $newPurchase$")
            }.joinToString(" و ")
            VoiceParsedAction.InventoryAction(
                product = matchedProd,
                newQuantity = newQty,
                newRetailPrice = newRetail,
                newPurchasePrice = newPurchase,
                summaryAr = "تحديث (${matchedProd.name}): $desc"
            )
        } else {
            val cleanedQuery = text
                .replace(Regex("""^(ابحث عن|بحث عن|بحث|دور على)\s+"""), "")
                .trim()
            VoiceParsedAction.InventoryAction(
                product = matchedProd,
                searchQuery = cleanedQuery,
                summaryAr = if (matchedProd != null) "العثور على: ${matchedProd.name}" else "بحث في المخزون عن: $cleanedQuery"
            )
        }
    }

    private fun parsePartyCommand(
        text: String,
        customers: List<CustomerEntity>,
        suppliers: List<SupplierEntity>
    ): VoiceParsedAction.PartyAction {
        val norm = CatalogBulkImportEngine.normalizeArabicKey(text)
        val isSupplier = norm.contains("مورد")
        val isCreate = norm.contains("جديد") || norm.contains("اضف") || norm.contains("انشئ") || norm.contains("هاتف") || norm.contains("عنوان")

        val phoneMatch = Regex("""(\+?\d[\d\s\-]{6,14}\d)""").find(CatalogBulkImportEngine.normalizeDigits(text))
        val phone = phoneMatch?.value?.replace(" ", "").orEmpty()
        val address = extractLabeledPhrase(text, listOf("عنوان", "العنوان", "منطقه", "المنطقة"), listOf("هاتف", "الهاتف", "ملاحظات"))
        val name = extractLabeledPhrase(
            text,
            listOf("زبون جديد", "مورد جديد", "اسم الزبون", "اسم المورد", "زبون", "مورد", "اسم"),
            listOf("هاتف", "الهاتف", "جوال", "رقم", "عنوان", "العنوان", "ملاحظة")
        ).ifBlank {
            text.replace(Regex("""(\+?\d[\d\s\-]{6,14}\d)"""), "")
                .replace(Regex("""^(بحث عن|بحث)\s+"""), "")
                .trim()
        }

        val custMatch = customers.firstOrNull {
            val n = CatalogBulkImportEngine.normalizeArabicKey(it.name)
            norm.contains(n) || (name.length >= 2 && n.contains(CatalogBulkImportEngine.normalizeArabicKey(name)))
        }
        val supMatch = suppliers.firstOrNull {
            val n = CatalogBulkImportEngine.normalizeArabicKey(it.name)
            norm.contains(n) || (name.length >= 2 && n.contains(CatalogBulkImportEngine.normalizeArabicKey(name)))
        }

        val summary = if (isCreate) {
            "إضافة ${if (isSupplier) "مورّد" else "زبون"} جديد: $name" +
                (if (phone.isNotBlank()) " • $phone" else "") +
                (if (address.isNotBlank()) " • $address" else "")
        } else {
            "بحث في الجهات عن: $name"
        }

        return VoiceParsedAction.PartyAction(
            isSupplier = isSupplier,
            isCreate = isCreate,
            matchedCustomer = custMatch,
            matchedSupplier = supMatch,
            name = name,
            phone = phone,
            address = address,
            searchQuery = name,
            summaryAr = summary
        )
    }

    private fun parseExpenseCommand(
        text: String,
        defaultCurrency: CurrencyCode,
        nowMillis: Long
    ): VoiceParsedAction.ExpenseAction {
        val norm = CatalogBulkImportEngine.normalizeArabicKey(text)
        val isWithdrawal = norm.contains("سحب شخصي") || norm.contains("سحب المالك") || norm.contains("مسحوبات")
        val entryType = if (isWithdrawal) ExpenseEntryType.OWNER_WITHDRAWAL else ExpenseEntryType.EXPENSE
        val currency = detectCurrency(norm, defaultCurrency)

        val amount = extractFirstNumber(norm)
        val dateKey = when {
            norm.contains("امس") || norm.contains("البارحه") || norm.contains("مبارح") ->
                CurrencyUtils.todayDateKey(nowMillis - 24L * 3600L * 1000L)
            else -> CurrencyUtils.todayDateKey(nowMillis)
        }

        val category = when {
            isWithdrawal -> "سحب المالك"
            norm.contains("كهربا") || norm.contains("مولد") || norm.contains("امبير") -> "كهرباء"
            norm.contains("ايجار") -> "إيجار"
            norm.contains("راتب") || norm.contains("رواتب") || norm.contains("اجور") -> "رواتب"
            norm.contains("نقل") || norm.contains("مواصلات") || norm.contains("بنزين") || norm.contains("شحن") -> "نقل"
            norm.contains("صيانه") -> "صيانة"
            else -> "أخرى"
        }

        val cleanedTitle = text
            .replace(Regex("""\d+(\.\d+)?"""), " ")
            .replace(Regex("""(دولار|ليرة|سوري|ل\.س|\$|USD|SYP|اليوم|أمس|امس|البارحة|مبارح|مصروف|سحب شخصي|سحب للمالك)"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .ifBlank { if (isWithdrawal) "سحب شخصي" else category }

        val summary = buildString {
            append(if (isWithdrawal) "سحب شخصي: " else "مصروف ($category): ")
            append(cleanedTitle)
            if (amount != null) append(" • $amount ${currency.symbolAr}")
            append(" • $dateKey")
        }
        val warnings = if (amount == null || amount <= 0.0) listOf("لم يُسمع المبلغ بوضوح — أدخله أو عدّل النص") else emptyList()

        return VoiceParsedAction.ExpenseAction(
            title = cleanedTitle,
            category = category,
            amount = amount,
            currency = currency,
            entryType = entryType,
            expenseDateKey = dateKey,
            note = text,
            summaryAr = summary,
            warnings = warnings
        )
    }

    // --- Helpers ---

    private fun splitOrderSegments(text: String): List<String> {
        val preSplit = text
            .replace(Regex("""^(بيع|بيعلي|بدي ابيع|اشترى|شراء|اضف|أضف|فاتوره|فاتورة)\s+"""), "")
            .replace(Regex("""\s+(للزبون|للعميل|من المورد|من مورد|نقدي|اجل|آجل|دين).*$"""), "")
        return preSplit
            .split(Regex("""\s*(?:،|,|\+|و\s+(?=\d|[أ-ي]))\s*"""))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
    }

    private fun matchSegmentToProduct(segment: String, products: List<ProductEntity>): VoiceMatchedOrderLine? {
        val normSeg = CatalogBulkImportEngine.normalizeArabicKey(segment)
        val qtyMatch = Regex("""(?:^|\s)(\d+(?:\.\d+)?)(?=\s|$)""").find(normSeg)
        val qty = qtyMatch?.groupValues?.get(1)?.toDoubleOrNull() ?: 1.0

        val detectedUnit = CatalogBulkImportEngine.supportedUnits.firstOrNull { u ->
            val uKey = CatalogBulkImportEngine.normalizeArabicKey(u)
            Regex("""(?:^|\s)$uKey(?=\s|$)""").containsMatchIn(normSeg)
        }

        val cleanedForProduct = normSeg
            .replace(Regex("""(?:^|\s)\d+(?:\.\d+)?(?=\s|$)"""), " ")
            .let { s ->
                var acc = s
                CatalogBulkImportEngine.supportedUnits.forEach { u ->
                    acc = acc.replace(Regex("""(?:^|\s)${CatalogBulkImportEngine.normalizeArabicKey(u)}(?=\s|$)"""), " ")
                }
                acc
            }
            .trim()

        val best = findBestProductMatch(cleanedForProduct.ifBlank { normSeg }, products) ?: return null
        return VoiceMatchedOrderLine(
            spokenFragment = segment,
            product = best.first,
            quantity = qty.coerceAtLeast(0.01),
            unit = detectedUnit ?: best.first.unit,
            matchScore = best.second
        )
    }

    fun findBestProductMatch(query: String, products: List<ProductEntity>): Pair<ProductEntity, Double>? {
        val qNorm = expandSynonyms(CatalogBulkImportEngine.normalizeArabicKey(query))
        if (qNorm.isBlank()) return null
        val qTokens = qNorm.split(' ').filter { it.length >= 2 }.toSet()

        var bestProd: ProductEntity? = null
        var bestScore = 0.0

        for (p in products) {
            if (p.deleted) continue
            val pNorm = expandSynonyms(CatalogBulkImportEngine.normalizeArabicKey(p.name))
            val score = when {
                pNorm == qNorm -> 1.0
                p.sku.isNotBlank() && p.sku.equals(query.trim(), ignoreCase = true) -> 1.0
                p.barcode.isNotBlank() && p.barcode == query.trim() -> 1.0
                pNorm.contains(qNorm) && qNorm.length >= 3 -> 0.88
                qNorm.contains(pNorm) && pNorm.length >= 3 -> 0.85
                else -> {
                    val pTokens = pNorm.split(' ').filter { it.length >= 2 }.toSet()
                    if (qTokens.isEmpty() || pTokens.isEmpty()) 0.0
                    else {
                        val overlap = qTokens.intersect(pTokens).size.toDouble()
                        val partialMatches = qTokens.count { qt -> pTokens.any { pt -> pt.contains(qt) || qt.contains(pt) } }
                        val combined = maxOf(overlap, partialMatches * 0.8)
                        val symmetric = combined / maxOf(qTokens.size, pTokens.size).toDouble()
                        val productRecall = combined / pTokens.size.toDouble()
                        if (overlap >= 2.0) maxOf(symmetric, 0.45 + 0.4 * productRecall)
                        else maxOf(symmetric, productRecall * 0.7)
                    }
                }
            }
            if (score > bestScore) {
                bestScore = score
                bestProd = p
            }
        }

        return if (bestProd != null && bestScore >= 0.34) bestProd to bestScore else null
    }

    private fun expandSynonyms(norm: String): String {
        return norm.split(' ').joinToString(" ") { token ->
            synonymTokens[token] ?: token
        }
    }

    private fun extractCustomer(text: String, customers: List<CustomerEntity>): Pair<CustomerEntity?, String> {
        val spoken = extractLabeledPhrase(text, listOf("للزبون", "للعميل", "الزبون", "زبون"), listOf("نقدي", "اجل", "آجل", "دين", "جزئي", "دولار", "سوري"))
        val spokenNorm = CatalogBulkImportEngine.normalizeArabicKey(spoken)
        val normText = spokenNorm.ifBlank { CatalogBulkImportEngine.normalizeArabicKey(text) }
        val match = customers.firstOrNull { c ->
            val cn = CatalogBulkImportEngine.normalizeArabicKey(c.name)
            cn.isNotBlank() && (normText.contains(cn) || (spokenNorm.length >= 2 && cn.contains(spokenNorm)))
        }
        return match to spoken
    }

    private fun extractSupplier(text: String, suppliers: List<SupplierEntity>): Pair<SupplierEntity?, String> {
        val spoken = extractLabeledPhrase(text, listOf("من المورد", "من مورد", "المورد", "مورد"), listOf("نقدي", "اجل", "آجل", "دين", "بسعر", "سعر", "دولار", "سوري"))
        val spokenNorm = CatalogBulkImportEngine.normalizeArabicKey(spoken)
        val normText = spokenNorm.ifBlank { CatalogBulkImportEngine.normalizeArabicKey(text) }
        val match = suppliers.firstOrNull { s ->
            val sn = CatalogBulkImportEngine.normalizeArabicKey(s.name)
            sn.isNotBlank() && (normText.contains(sn) || (spokenNorm.length >= 2 && sn.contains(spokenNorm)))
        }
        return match to spoken
    }

    private fun detectCurrency(norm: String, defaultCurrency: CurrencyCode): CurrencyCode = when {
        norm.contains("سوري") || norm.contains("ليره") || norm.contains("ل س") || norm.contains("syp") -> CurrencyCode.SYP
        norm.contains("دولار") || norm.contains("$") || norm.contains("usd") -> CurrencyCode.USD
        else -> defaultCurrency
    }

    private fun extractFirstNumber(text: String): Double? =
        Regex("""(\d+(?:\.\d+)?)""").find(text)?.groupValues?.get(1)?.toDoubleOrNull()

    private fun extractLastNumber(text: String): Double? =
        Regex("""(\d+(?:\.\d+)?)""").findAll(text).lastOrNull()?.groupValues?.get(1)?.toDoubleOrNull()

    private fun extractLabeledNumber(norm: String, labels: List<String>): Double? {
        for (label in labels.sortedByDescending { it.length }) {
            val lNorm = CatalogBulkImportEngine.normalizeArabicKey(label)
            val regex = Regex("""(?:^|\s)${Regex.escape(lNorm)}\s+(?:هو\s+|بـ\s*)?(\d+(?:\.\d+)?)""")
            val found = regex.find(norm)?.groupValues?.get(1)?.toDoubleOrNull()
            if (found != null) return found
        }
        return null
    }

    private fun extractLabeledToken(norm: String, labels: List<String>): String {
        for (label in labels.sortedByDescending { it.length }) {
            val lNorm = CatalogBulkImportEngine.normalizeArabicKey(label)
            val regex = Regex("""(?:^|\s)${Regex.escape(lNorm)}\s+([^\s]+)""")
            val found = regex.find(norm)?.groupValues?.get(1)?.trim()
            if (!found.isNullOrBlank()) return found
        }
        return ""
    }

    private fun extractLabeledPhrase(
        rawText: String,
        labels: List<String>,
        stopKeywords: List<String>
    ): String {
        for (label in labels.sortedByDescending { it.length }) {
            val idx = rawText.indexOf(label)
            if (idx >= 0) {
                val after = rawText.substring(idx + label.length).trim()
                if (stopKeywords.isEmpty()) return after
                var cutIdx = after.length
                for (stop in stopKeywords) {
                    val m = Regex("""(?<=^|\s)${Regex.escape(stop)}(?=\s|$)""").find(after)
                    if (m != null && m.range.first < cutIdx) {
                        cutIdx = m.range.first
                    }
                }
                val slice = after.substring(0, cutIdx).trim()
                if (slice.isNotBlank()) return slice
            }
        }
        return ""
    }

    private fun Double.formatQty(): String =
        if (this % 1.0 == 0.0) this.toLong().toString() else String.format(Locale.US, "%.2f", this)
}
