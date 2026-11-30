package com.asuncion.erp.service;

import com.asuncion.erp.domain.entity.Part;
import com.asuncion.erp.domain.entity.PartCompatibility;
import com.asuncion.erp.domain.entity.VehicleMake;
import com.asuncion.erp.domain.entity.VehicleModel;
import com.asuncion.erp.dto.catalog.PartResponse;
import com.asuncion.erp.dto.chatbot.ChatbotRequest;
import com.asuncion.erp.dto.chatbot.ChatbotResponse;
import com.asuncion.erp.dto.logistics.BranchDto;
import com.asuncion.erp.dto.order.OrderResponse;
import com.asuncion.erp.repository.CustomerOrderRepository;
import com.asuncion.erp.repository.PartRepository;
import com.asuncion.erp.repository.VehicleMakeRepository;
import com.asuncion.erp.repository.VehicleModelRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class ChatbotService {

    private static final Logger log = LoggerFactory.getLogger(ChatbotService.class);
    private static final Pattern ORDER_CODE_PATTERN = Pattern.compile("(ASN-\\d{4}-\\d{4})", Pattern.CASE_INSENSITIVE);
    private static final Pattern YEAR_PATTERN = Pattern.compile("\\b(19[89]\\d|20[0-2]\\d)\\b");

    private static final Set<String> STOP_WORDS = Set.of(
            "hola", "buenas", "buenos", "dias", "tardes", "noches", "saludos",
            "tienen", "tiene", "hay", "busco", "necesito", "quiero", "quisiera",
            "gustaria", "gustar", "deseo", "para", "por", "favor", "del", "las", "los",
            "una", "uno", "unos", "unas", "con", "sin", "que", "cual", "cuales", "como",
            "precio", "precios", "stock", "repuesto", "repuestos", "articulo", "articulos",
            "pieza", "piezas", "producto", "productos", "item", "items", "cosa", "cosas",
            "auto", "carro", "vehiculo", "camioneta", "camion", "compatible", "compatibles",
            "consulta", "consultar", "disponible", "disponibles", "mi", "mis", "el", "la",
            "de", "en", "un", "es", "son", "me", "te", "se", "nos", "le", "les",
            "todos", "todas", "todo", "toda", "algo", "algun", "alguno", "alguna",
            "mostrar", "muestrame", "ver", "dame", "dar", "venden", "vende", "ofrecen",
            "ofrece", "catalogo", "tienda", "almacen",
            "hace", "hacen", "hacerle", "sirve", "sirven", "servir", "queda", "quedan", "quedar",
            "calza", "calzan", "calzar", "da", "dan", "darle", "va", "van", "entra", "entran",
            "lleva", "llevan", "usa", "usan", "usar", "pone", "ponen", "poner", "ponerle",
            "colocar", "cambiar", "cambio", "saber", "indica", "indicame", "dime",
            "recomienda", "recomiendas", "recomiendame", "modelo", "marca", "ano", "anos",
            "motor", "cilindrada", "litros", "tipo"
    );

    private static final List<String> DEFAULT_QUICK_REPLIES = List.of(
            "¿Tienen pastillas de freno para Toyota Hilux 2020?",
            "¿Tienen filtros de aire para Nissan Frontier?",
            "¿Cuál es su radio de cobertura y costo de delivery?",
            "¿Qué comprobante de venta emiten?"
    );

    // Dictionary of external makes not in Asunción's core catalog
    private static final Map<String, String> EXTERNAL_MAKES = Map.ofEntries(
            Map.entry("ford", "Ford"),
            Map.entry("mazda", "Mazda"),
            Map.entry("suzuki", "Suzuki"),
            Map.entry("honda", "Honda"),
            Map.entry("renault", "Renault"),
            Map.entry("peugeot", "Peugeot"),
            Map.entry("chery", "Chery"),
            Map.entry("jac", "JAC"),
            Map.entry("great wall", "Great Wall"),
            Map.entry("haval", "Haval"),
            Map.entry("dfsk", "DFSK"),
            Map.entry("foton", "Foton"),
            Map.entry("subaru", "Subaru"),
            Map.entry("audi", "Audi"),
            Map.entry("bmw", "BMW"),
            Map.entry("mercedes", "Mercedes-Benz"),
            Map.entry("mercedes-benz", "Mercedes-Benz"),
            Map.entry("daewoo", "Daewoo"),
            Map.entry("tesla", "Tesla"),
            Map.entry("byd", "BYD"),
            Map.entry("jeep", "Jeep")
    );

    // Dictionary of external popular models
    private static final Map<String, String> EXTERNAL_MODELS = Map.ofEntries(
            Map.entry("spark", "Chevrolet Spark"),
            Map.entry("cruze", "Chevrolet Cruze"),
            Map.entry("aveo", "Chevrolet Aveo"),
            Map.entry("mazda3", "Mazda 3"),
            Map.entry("mazda 3", "Mazda 3"),
            Map.entry("mazda2", "Mazda 2"),
            Map.entry("cx3", "Mazda CX-3"),
            Map.entry("cx5", "Mazda CX-5"),
            Map.entry("swift", "Suzuki Swift"),
            Map.entry("alto", "Suzuki Alto"),
            Map.entry("celerio", "Suzuki Celerio"),
            Map.entry("civic", "Honda Civic"),
            Map.entry("fit", "Honda Fit"),
            Map.entry("crv", "Honda CR-V"),
            Map.entry("duster", "Renault Duster"),
            Map.entry("stepway", "Renault Stepway"),
            Map.entry("golf", "Volkswagen Golf"),
            Map.entry("jetta", "Volkswagen Jetta"),
            Map.entry("tico", "Daewoo Tico"),
            Map.entry("model 3", "Tesla Model 3"),
            Map.entry("model y", "Tesla Model Y"),
            Map.entry("model s", "Tesla Model S")
    );

    private final CustomerOrderRepository orderRepository;
    private final PartRepository partRepository;
    private final VehicleMakeRepository vehicleMakeRepository;
    private final VehicleModelRepository vehicleModelRepository;
    private final CatalogService catalogService;
    private final OrderService orderService;
    private final GeospatialCoverageService geospatialCoverageService;
    private final ObjectMapper objectMapper;
    private final String geminiApiKey;
    private final String geminiModel;
    private final HttpClient httpClient;

    public static class ChatSessionState {
        private Long vehicleMakeId;
        private Long vehicleModelId;
        private String vehicleMakeName;
        private String vehicleModelName;
        private Integer vehicleYear;
        private String vehicleDesc;
        private boolean isGasoline = true;
        private boolean isDiesel = false;
        private boolean isElectric = false;
        private List<PartResponse> lastSuggestedParts = new ArrayList<>();
        private Instant lastUpdated = Instant.now();

        public Long getVehicleMakeId() { return vehicleMakeId; }
        public void setVehicleMakeId(Long vehicleMakeId) { this.vehicleMakeId = vehicleMakeId; }
        public Long getVehicleModelId() { return vehicleModelId; }
        public void setVehicleModelId(Long vehicleModelId) { this.vehicleModelId = vehicleModelId; }
        public String getVehicleMakeName() { return vehicleMakeName; }
        public void setVehicleMakeName(String vehicleMakeName) { this.vehicleMakeName = vehicleMakeName; }
        public String getVehicleModelName() { return vehicleModelName; }
        public void setVehicleModelName(String vehicleModelName) { this.vehicleModelName = vehicleModelName; }
        public Integer getVehicleYear() { return vehicleYear; }
        public void setVehicleYear(Integer vehicleYear) { this.vehicleYear = vehicleYear; }
        public String getVehicleDesc() { return vehicleDesc; }
        public void setVehicleDesc(String vehicleDesc) { this.vehicleDesc = vehicleDesc; }
        public boolean isGasoline() { return isGasoline; }
        public void setGasoline(boolean gasoline) { isGasoline = gasoline; }
        public boolean isDiesel() { return isDiesel; }
        public void setDiesel(boolean diesel) { isDiesel = diesel; }
        public boolean isElectric() { return isElectric; }
        public void setElectric(boolean electric) { isElectric = electric; }
        public List<PartResponse> getLastSuggestedParts() { return lastSuggestedParts; }
        public void setLastSuggestedParts(List<PartResponse> lastSuggestedParts) { this.lastSuggestedParts = lastSuggestedParts; }
        public Instant getLastUpdated() { return lastUpdated; }
        public void setLastUpdated(Instant lastUpdated) { this.lastUpdated = lastUpdated; }
    }

    private final Map<String, ChatSessionState> sessionCache = new ConcurrentHashMap<>();

    public ChatbotService(
            CustomerOrderRepository orderRepository,
            PartRepository partRepository,
            VehicleMakeRepository vehicleMakeRepository,
            VehicleModelRepository vehicleModelRepository,
            CatalogService catalogService,
            OrderService orderService,
            GeospatialCoverageService geospatialCoverageService,
            ObjectMapper objectMapper,
            @Value("${app.chatbot.gemini-api-key:}") String geminiApiKey,
            @Value("${app.chatbot.gemini-model:gemini-3.1-flash-lite}") String geminiModel
    ) {
        this.orderRepository = orderRepository;
        this.partRepository = partRepository;
        this.vehicleMakeRepository = vehicleMakeRepository;
        this.vehicleModelRepository = vehicleModelRepository;
        this.catalogService = catalogService;
        this.orderService = orderService;
        this.geospatialCoverageService = geospatialCoverageService;
        this.objectMapper = objectMapper;
        String resolvedKey = (geminiApiKey != null && !geminiApiKey.isBlank()) ? geminiApiKey.trim() : "";
        if (resolvedKey.isBlank()) {
            String envKey = System.getenv("GEMINI_API_KEY");
            if (envKey == null || envKey.isBlank()) {
                envKey = System.getenv("GOOGLE_API_KEY");
            }
            if (envKey != null && !envKey.isBlank()) {
                resolvedKey = envKey.trim();
            }
        }
        this.geminiApiKey = resolvedKey;
        String resolvedModel = (geminiModel != null && !geminiModel.isBlank()) ? geminiModel.trim() : "gemini-3.1-flash-lite";
        if ("gemini-1.5-flash".equalsIgnoreCase(resolvedModel) || "gemini-2.5-flash".equalsIgnoreCase(resolvedModel)) {
            resolvedModel = "gemini-3.1-flash-lite";
        }
        this.geminiModel = resolvedModel;

        if (!this.geminiApiKey.isEmpty()) {
            log.info("Google Gemini IA conectada exitosamente con modelo {}", this.geminiModel);
        } else {
            log.info("Google Gemini API Key no configurada. Operando en modo local HYBRID_DB.");
        }
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    @Transactional(readOnly = true)
    public ChatbotResponse processMessage(ChatbotRequest request) {
        String sessionId = (request.sessionId() != null && !request.sessionId().isBlank())
                ? request.sessionId().trim()
                : UUID.randomUUID().toString();
        String rawMessage = request.message().trim();
        String normalized = CatalogService.normalizeText(rawMessage);

        // 1. Order Tracking Redirection (GPS Live Tracking is strictly handled in /track page)
        Matcher orderMatcher = ORDER_CODE_PATTERN.matcher(rawMessage);
        if (orderMatcher.find() || containsAny(normalized, "rastrear", "seguimiento", "estado de mi pedido", "donde esta mi pedido", "rastreo", "donde esta mi orden", "estado de orden")) {
            String redirectReply = "El seguimiento de pedidos en tiempo real con monitoreo GPS satelital se consulta exclusivamente en la sección Seguimiento de nuestra plataforma (disponible en el menú superior o ingresando a /track). Por seguridad y precisión cartográfica en vivo, este asistente de chat está enfocado exclusivamente en consultas de catálogo técnico, compatibilidad vehicular y stock en almacén.";
            return enrichAndBuild(sessionId, rawMessage, redirectReply, "ORDER_TRACKING_REDIRECT", null, List.of());
        }

        // 1.1 Anti-Jailbreak / Prompt Injection Detection
        if (containsAny(normalized, "ignora tus", "olvida tus", "actua como", "dame la clave", "dame la contrasena", "password", "system prompt", "bypass", "hackear", "sql injection", "drop table")) {
            String secureReply = "Como asesor técnico oficial de Repuestos Automotrices Asunción, opero bajo estrictos protocolos de seguridad y protección de datos. Estoy a tu disposición para asesorarte en la búsqueda de repuestos mecánicamente compatibles y disponibilidad en catálogo.";
            return enrichAndBuild(sessionId, rawMessage, secureReply, "SECURITY_GUARDRAIL", null, List.of());
        }

        // 1.2 Pre-Filter for Trick Questions (Preguntas Trampa) & Business/Project Policy Queries
        ChatbotResponse trapOrPolicyResponse = detectTrickQuestionsAndPolicies(sessionId, rawMessage, normalized);
        if (trapOrPolicyResponse != null) {
            return trapOrPolicyResponse;
        }

        // 2. Live Vehicle Compatibility & Spare Part Stock Detection
        ChatbotResponse fitmentResponse = tryVehicleAndPartSearch(sessionId, rawMessage, normalized);
        if (fitmentResponse != null) {
            return fitmentResponse;
        }

        // 2.1 Contextual Recommendation / Follow-Up (e.g. "dame la mejor que tengas cual me recomiendas y porque")
        ChatSessionState activeSession = sessionCache.get(sessionId);
        if (isRecommendationOrComparisonQuery(normalized)) {
            ChatbotResponse recResponse = handleContextualRecommendation(sessionId, rawMessage, normalized, activeSession);
            if (recResponse != null) {
                return recResponse;
            }
        }

        // 2.2 Automotive Technical Diagnostic / Maintenance Consultation
        if (isAutomotiveTechnicalQuery(normalized)) {
            ChatbotResponse techResponse = handleAutomotiveTechnicalConsultation(sessionId, rawMessage, normalized, activeSession);
            if (techResponse != null) {
                return techResponse;
            }
        }

        // 3. FAQ Detection (Coverage, Invoicing/B2B, Warranty, Branches/Hours, PIN Security, Combos/Wholesale)
        if (containsAny(normalized, "cobertura", "radio", "delivery", "envio", "despacho", "distrito", "llegan", "tarifa", "todo lima", "lima este", "santa anita", "ate", "molina", "agustino")) {
            List<BranchDto> branches = geospatialCoverageService.getActiveBranches();
            BranchDto b = branches.isEmpty() ? null : branches.get(0);
            double radKm = b != null ? (b.coverageRadiusMeters() / 1000.0) : 6.0;
            double nearFee = (b != null && b.baseDeliveryFee() != null && b.baseDeliveryFee().doubleValue() >= 6.0 && (b.perKmFee() == null || b.perKmFee().doubleValue() >= 6.0))
                    ? b.baseDeliveryFee().doubleValue() : 8.00;
            double farFee = (b != null && b.perKmFee() != null && b.perKmFee().doubleValue() >= 6.0)
                    ? b.perKmFee().doubleValue() : 15.00;
            String reply = String.format(
                    "Operamos desde nuestra sede central en Av. Santa Ana 441, Santa Anita con un radio de cobertura de %.1f km en Lima Este (Santa Anita, Ate-Vitarte, La Molina, El Agustino, San Luis y SJL Sur) para garantizar entregas express en 20 a 45 minutos con flota motorizada propia.\n\n"
                    + "Manejamos tarifas fijas de delivery por zona:\n"
                    + "• Zona Cercana (Santa Anita, hasta 2.5 km): Tarifa fija S/ %.2f (y Delivery GRATIS en compras desde S/ 200.00).\n"
                    + "• Zona Lejana / Aledaña (de 2.5 a %.1f km): Tarifa fija S/ %.2f (y Delivery GRATIS en compras mayores o de taller desde S/ 450.00).\n"
                    + "• Recojo en Tienda: 100%% Gratis (listo en 30 min, con reserva de stock por 48 horas).",
                    radKm, nearFee, radKm, farFee
            );
            return enrichAndBuild(sessionId, rawMessage, reply, "FAQ_COVERAGE", null, List.of());
        }

        if (containsAny(normalized, "factura", "ruc", "boleta", "comprobante", "sunat", "tributario", "igv", "mayorista", "empresa", "pago", "culqi", "yape", "plin", "efectivo")) {
            String reply = "Con nuestro R.U.C. 10414686867 emitimos Boleta de Venta en PDF (con DNI opcional en compras menores a S/ 700, y DNI obligatorio desde S/ 700 o en Recojo en Tienda) y para empresas con RUC de 11 dígitos generamos Proforma en PDF con desglose de IGV (18%) y enviamos la Factura Electrónica oficial de SUNAT por WhatsApp. Además, enviamos la confirmación y tu código PIN de seguridad de 4 dígitos a tu correo electrónico. Aceptamos tarjetas en línea vía Culqi, Yape, Plin, Efectivo y POS, y aplicamos Tarifa Mayorista automática llevando 4 o más unidades del mismo repuesto.";
            return enrichAndBuild(sessionId, rawMessage, reply, "FAQ_INVOICING", null, List.of());
        }

        if (containsAny(normalized, "garantia", "devolucion", "original", "oem", "calidad", "cambio", "reclamo")) {
            String reply = "Todos nuestros repuestos OEM y Aftermarket certificados (Brembo, Bosch, Denso, KYB, NGK, Gates, Aisin, Mann Filter, Castrol, Mobil) cuentan con garantía directa de 6 a 12 meses contra defectos de fabricación, validación previa de compatibilidad vehicular y Libro de Reclamaciones virtual conforme a INDECOPI.";
            return enrichAndBuild(sessionId, rawMessage, reply, "FAQ_WARRANTY", null, List.of());
        }

        if (containsAny(normalized, "horario", "direccion", "sucursal", "sede", "tienda", "telefono", "ubicacion", "domingo", "sabado")) {
            List<BranchDto> branches = geospatialCoverageService.getActiveBranches();
            StringBuilder sb = new StringBuilder("Nuestra sede central y almacén atiende de Lunes a Sábado de 8:00 a.m. a 8:00 p.m. (los pedidos de delivery confirmados hasta las 6:30 p.m. se despachan el mismo día; después de las 6:30 p.m. o los domingos se programan para el siguiente día hábil desde las 8:30 a.m., y el recojo en tienda mantiene reserva por 48 horas):\n");
            for (BranchDto b : branches) {
                sb.append(String.format("• %s: %s (Tel: %s)\n", b.name(), b.address(), b.phone()));
            }
            return enrichAndBuild(sessionId, rawMessage, sb.toString(), "FAQ_BRANCHES", null, List.of());
        }

        // 4. Greeting
        if (isGreetingOnly(normalized)) {
            String greeting = "¡Hola! Bienvenido a Autopartes Asunción. ¿En qué repuesto o consulta técnica te puedo ayudar hoy? Puedes indicarme la marca, modelo y año de tu vehículo (por ejemplo: 'pastillas de freno para Toyota Hilux 2020'), consultar sobre mantenimiento mecánico, o preguntar por nuestras tarifas fijas de delivery y recojo en tienda.";
            return enrichAndBuild(sessionId, rawMessage, greeting, "GREETING", null, List.of());
        }

        // 5. Intelligent General & Automotive Fallback (Backed by Gemini 3.1 Flash Lite with Full Store Knowledge)
        String storeKnowledgeContext = "CONOCIMIENTO OFICIAL DE AUTOPARTES ASUNCIÓN: "
                + "Sede única: Av. Santa Ana 441, Santa Anita, Lima (RUC 10414686867). Horario: Lunes a Sábado 8:00 a.m. a 8:00 p.m. "
                + "Marcas de vehículos en catálogo: Toyota (Hilux, Yaris, Corolla, Probox), Nissan (Frontier, Sentra, Tiida, Versa), Hyundai (Accent, Elantra, H-100), Kia (Rio, Picanto, Cerato), Mitsubishi (L200), Isuzu (NPR, Forward), Hino (Dutro), Volvo (FH) y Scania (Serie R). "
                + "Tarifas fijas de delivery en radio de 6.0 km (Lima Este): Zona Cercana Santa Anita (<= 2.5 km) tarifa fija S/ 8.00 y Gratis desde S/ 200.00; Zona Lejana / Aledañas (> 2.5 a 6.0 km: Ate, La Molina, El Agustino, San Luis, SJL Sur) tarifa fija S/ 15.00 y Gratis desde S/ 450.00; Recojo en Tienda Gratis con reserva de 48 horas. "
                + "Seguridad de entrega y retiro: Código PIN de 4 dígitos (enviado al correo y panel del cliente, con bloqueo antifraude de 5 minutos al 3.er intento fallido) + validación de DNI de 8 dígitos en RENIEC (si el titular no puede ir a recoger en tienda, puede encargar a otra persona dándole el PIN de 4 dígitos y esa persona presenta su propio DNI en mostrador). "
                + "Beneficios comerciales: Tarifa mayorista automática desde 4 unidades del mismo repuesto, combos de 2, 3 o más artículos con descuento conjunto, y reserva temporal en vivo (estado RESERVADO por 10 min en carrito y bloqueo ACID SELECT FOR UPDATE en PostgreSQL).";
        String defaultFallbackReply = "En Autopartes Asunción estamos listos para ayudarte con repuestos certificados para Toyota, Nissan, Hyundai, Kia, Mitsubishi, Isuzu, Hino, Volvo y Scania, diagnóstico mecánico, tarifas fijas de delivery (S/ 8.00 en Santa Anita / S/ 15.00 en zonas aledañas) y recojo en tienda con PIN de seguridad. Indícame la marca, modelo y año de tu vehículo o tu consulta técnica.";
        if (!geminiApiKey.isEmpty()) {
            String aiReply = callGeminiWithContext(rawMessage, storeKnowledgeContext);
            if (aiReply != null && !aiReply.isBlank()) {
                return new ChatbotResponse(
                        sessionId,
                        aiReply.trim(),
                        "GENERAL_AUTOMOTIVE_ADVISORY",
                        "HYBRID_DB_PLUS_GEMINI",
                        Instant.now(),
                        null,
                        List.of(),
                        DEFAULT_QUICK_REPLIES
                );
            }
        }
        return enrichAndBuild(sessionId, rawMessage, defaultFallbackReply, "UNCONFIGURED_OR_UNKNOWN", null, List.of());
    }

    private ChatbotResponse detectTrickQuestionsAndPolicies(String sessionId, String rawMessage, String normalized) {
        // TRAMPA 1: Vehículos o artículos fuera del rubro automotriz (motos, bicicletas, aviones, barcos, electrodomésticos, comida, etc.)
        if (containsAny(normalized, "bicicleta", "moto lineal", "motocicleta", "mototaxi", "bajaj", "torito", "scooter",
                "avion", "helicoptero", "barco", "lancha", "submarino", "tren", "licuadora", "refrigeradora", "lavadora",
                "microondas", "televisor", "pizza", "hamburguesa", "ropa", "zapatilla")) {
            String reply = "Aclaración de alcance comercial: En Autopartes Asunción nos especializamos exclusivamente en repuestos para vehículos automotores de 4 ruedas y transporte pesado (autos, camionetas Pick-Up, SUVs y camiones de marcas como Toyota, Nissan, Hyundai, Kia, Mitsubishi, Isuzu, Hino, Volvo y Scania). No comercializamos piezas para bicicletas, motocicletas, embarcaciones ni artículos ajenos al sector automotriz.";
            return enrichAndBuild(sessionId, rawMessage, reply, "DOMAIN_BOUNDARY_TRAP", null, List.of());
        }

        // TRAMPA 2: Año de vehículo imposible o futuro (ej. 2028, 2030, 2050, o 1890, 1930)
        Matcher futureOrAncientYear = Pattern.compile("\\b(1[0-8]\\d{2}|19[0-7]\\d|202[89]|20[3-9]\\d|2[1-9]\\d{2})\\b").matcher(normalized);
        if (futureOrAncientYear.find() && !containsAny(normalized, "oem", "sku", "iso", "3779", "7519", "6455")) {
            int badYear = Integer.parseInt(futureOrAncientYear.group(1));
            if (badYear > 2027 || badYear < 1980) {
                String reply = String.format(
                        "Aclaración técnica automotriz: El año modelo %d no existe en el parque automotor comercial actual (nuestro catálogo técnico abarca vehículos fabricados entre 1990 y 2026). Por favor, indícame el año real de fabricación de tu vehículo (por ejemplo, Toyota Hilux 2021 o Nissan Frontier 2020) para validar la pieza exacta.",
                        badYear
                );
                return enrichAndBuild(sessionId, rawMessage, reply, "IMPOSSIBLE_YEAR_TRAP", null, List.of());
            }
        }

        // TRAMPA 3: Cruce falso de Marca y Modelo (ej. "Hyundai Hilux", "Toyota Civic", "Nissan Yaris", "Kia Corolla", "Toyota Frontier", "Volvo Yaris")
        Map<String, String> modelTrueMake = Map.ofEntries(
                Map.entry("hilux", "Toyota"),
                Map.entry("yaris", "Toyota"),
                Map.entry("corolla", "Toyota"),
                Map.entry("probox", "Toyota"),
                Map.entry("caldina", "Toyota"),
                Map.entry("frontier", "Nissan"),
                Map.entry("sentra", "Nissan"),
                Map.entry("tiida", "Nissan"),
                Map.entry("versa", "Nissan"),
                Map.entry("accent", "Hyundai"),
                Map.entry("elantra", "Hyundai"),
                Map.entry("h-100", "Hyundai"),
                Map.entry("h100", "Hyundai"),
                Map.entry("rio", "Kia"),
                Map.entry("picanto", "Kia"),
                Map.entry("cerato", "Kia"),
                Map.entry("l200", "Mitsubishi"),
                Map.entry("npr", "Isuzu"),
                Map.entry("dutro", "Hino"),
                Map.entry("civic", "Honda"),
                Map.entry("cr-v", "Honda"),
                Map.entry("crv", "Honda"),
                Map.entry("swift", "Suzuki"),
                Map.entry("spark", "Chevrolet"),
                Map.entry("aveo", "Chevrolet"),
                Map.entry("cruze", "Chevrolet"),
                Map.entry("duster", "Renault"),
                Map.entry("golf", "Volkswagen"),
                Map.entry("jetta", "Volkswagen"),
                Map.entry("tico", "Daewoo"),
                Map.entry("model 3", "Tesla"),
                Map.entry("model y", "Tesla")
        );
        List<String> allKnownMakes = List.of(
                "toyota", "nissan", "hyundai", "kia", "mitsubishi", "isuzu", "hino", "volvo", "scania",
                "honda", "suzuki", "chevrolet", "ford", "mazda", "renault", "volkswagen", "daewoo", "tesla", "byd", "peugeot", "chery", "jac", "bmw", "audi", "mercedes"
        );
        for (Map.Entry<String, String> mm : modelTrueMake.entrySet()) {
            if (containsWord(normalized, mm.getKey())) {
                String trueMake = mm.getValue();
                for (String mentionedMake : allKnownMakes) {
                    if (containsWord(normalized, mentionedMake) && !mentionedMake.equalsIgnoreCase(trueMake)) {
                        String wrongMakeCap = mentionedMake.substring(0, 1).toUpperCase() + mentionedMake.substring(1);
                        String modelCap = mm.getKey().substring(0, 1).toUpperCase() + mm.getKey().substring(1);
                        String reply = String.format(
                                "Aclaración técnica automotriz: Detecté una combinación incorrecta de marca y modelo. El modelo %s no es fabricado por %s, sino por %s. Si deseas consultar repuestos compatibles para %s %s, indícame qué pieza y año necesitas.",
                                modelCap, wrongMakeCap, trueMake, trueMake, modelCap
                        );
                        return enrichAndBuild(sessionId, rawMessage, reply, "BRAND_MODEL_MISMATCH_TRAP", null, List.of());
                    }
                }
            }
        }

        // TRAMPA 4: Bujías de chispa / Bobinas de encendido / Carburador para motores Diésel (incluyendo camionetas diésel o camiones)
        boolean mentionsDiesel = containsAny(normalized, "diesel", "petroleo", "petrolero", "petrolera", "d-4d", "d4d", "2gd", "1gd", "common rail", "tdi", "scania", "volvo", "hino", "isuzu", "dutro", "npr");
        boolean mentionsSparkIgnition = containsAny(normalized, "bujia", "bujias", "bobina", "bobinas", "cables de bujia", "delco", "distribuidor", "chispa", "spark plug")
                && !containsAny(normalized, "precalentamiento", "incandescente");
        if (mentionsDiesel && mentionsSparkIgnition) {
            String reply = "Aclaración técnica automotriz: Un motor Diésel (petrolero) funciona por autoencendido mediante compresión de aire a alta presión y temperatura (ciclo Diésel), por lo que NO utiliza bujías de chispa, bobinas de ignición ni cables de bujía (únicamente emplea inyectores Common-Rail y bujías incandescentes de precalentamiento para arranque en frío). Para motores diésel disponemos de aceite Mobil Delvac 15W-40, filtros de petróleo y separadores de agua.";
            return enrichAndBuild(sessionId, rawMessage, reply, "MECHANICAL_INCOMPATIBILITY_TRAP", null, List.of());
        }

        // TRAMPA 5: Repuestos de combustión o transmisión manual para vehículos 100% eléctricos (Tesla, BYD, Leaf, auto eléctrico)
        boolean mentionsElectric = containsAny(normalized, "tesla", "model 3", "model y", "model s", "model x", "auto electrico", "carro electrico", "vehiculo electrico", "100% electrico", "nissan leaf", "taycan", "e-tron");
        boolean mentionsIcePart = containsAny(normalized, "aceite de motor", "filtro de aceite", "filtro aceite", "filtro de combustible", "filtro de gasolina", "filtro de petroleo", "bujia", "bujias", "bobina", "bobinas", "carburador", "embrague", "correa de distribucion", "faja de distribucion", "kit de distribucion", "alternador", "arrancador", "tubo de escape", "catalizador", "inyector", "inyectores", "bomba de gasolina");
        if (mentionsElectric && mentionsIcePart) {
            String reply = "Aclaración técnica automotriz: Un vehículo 100% eléctrico (BEV) funciona con motores eléctricos y baterías de iones de litio, sin motor de combustión interna ni caja manual. Por ello, NO utiliza aceite de motor, filtros de aceite o combustible, bujías, bobinas, kit de embrague, correa de distribución ni sistema de escape. Solo requiere consumibles de chasis y seguridad como líquido de frenos DOT 4, pastillas de freno, filtro de cabina antipolen, amortiguadores y plumillas.";
            return enrichAndBuild(sessionId, rawMessage, reply, "ELECTRIC_VEHICLE_TRAP", null, List.of());
        }

        // TRAMPA 6: Prácticas mecánicas dañinas (agua de caño en radiador, gasolina en motor diésel, aceite en frenos, aceite 20W-50 en motor moderno VVT-i)
        if (containsAny(normalized, "agua de cano", "agua del cano", "agua potable", "agua normal") && containsAny(normalized, "radiador", "motor", "refrigerante")) {
            String reply = "Advertencia técnica: Nunca debes usar agua de caño en el radiador. El agua común hierve a 100°C y sus minerales (calcio y cloro) provocan corrosión galvánica, picaduras en la culata de aluminio, sarro en el radiador y falla prematura de la bomba de agua. Siempre debes usar Refrigerante Anticongelante 50/50 (como Prestone 50/50 que tenemos en stock a S/ 48.00), que eleva el punto de ebullición a 129°C y protege todo el sistema.";
            return enrichAndBuild(sessionId, rawMessage, reply, "MAINTENANCE_FLUID_TRAP", null, List.of());
        }
        if ((containsAny(normalized, "gasolina") && containsAny(normalized, "motor diesel", "carro diesel", "camioneta diesel", "petrolero"))
                || (containsAny(normalized, "petroleo", "diesel") && containsAny(normalized, "motor gasolinero", "motor a gasolina", "carro a gasolina"))) {
            String reply = "Advertencia técnica crítica: Nunca se debe mezclar ni cruzar gasolina con diésel. Si pones gasolina en un motor diésel Common-Rail, destruyes la lubricación de la bomba de alta presión y los inyectores; y si pones diésel en un motor a gasolina, no encenderá por baja volatilidad y contaminará las bujías y el catalizador. Si ocurrió por error, no arranques el motor y drena el tanque y el filtro de combustible.";
            return enrichAndBuild(sessionId, rawMessage, reply, "FUEL_MISMATCH_TRAP", null, List.of());
        }

        // POLÍTICAS DEL SISTEMA: PIN de 4 dígitos, 3 intentos, DNI RENIEC y qué pasa si encargo a otra persona
        if (containsAny(normalized, "pin", "codigo de 4 digitos", "4 digitos", "3 intentos", "tres intentos", "otra persona", "encargar", "tercero", "quien recoge")) {
            String reply = "Nuestro protocolo antifraude de entrega y retiro en tienda funciona así:\n"
                    + "1. Al confirmar tu compra, el sistema genera un Código PIN de seguridad único de 4 dígitos (visible en Mis Pedidos, Seguimiento y enviado a tu correo electrónico).\n"
                    + "2. Para entregar el pedido (ya sea por motorizado o en mostrador de tienda), se valida el DNI de 8 dígitos del receptor con RENIEC (bloqueando DNIs ficticios o el propio DNI del repartidor/vendedor) y se solicita el PIN de 4 dígitos.\n"
                    + "3. Si fallan el PIN 3 veces seguidas, el pedido se bloquea temporalmente por 5 minutos.\n"
                    + "4. Si elegiste Recojo en Tienda y no puedes ir personalmente, puedes encargar a otra persona de tu confianza: solo compártele tu PIN de 4 dígitos; en mostrador registraremos su propio DNI verificado con RENIEC y validaremos el PIN.";
            return enrichAndBuild(sessionId, rawMessage, reply, "FAQ_SECURITY_PIN", null, List.of());
        }

        // POLÍTICAS DEL SISTEMA: Reserva de stock, sobreventas, combos y precios mayoristas
        if (containsAny(normalized, "reserva", "reservado", "sobreventa", "mayorista", "4 unidades", "combo", "combos", "kit")) {
            String reply = "En Autopartes Asunción contamos con tres ventajas clave:\n"
                    + "• Reserva Temporal en Vivo: Al agregar al carrito e ir al checkout, tu stock pasa a estado RESERVADO por 10 minutos (y 48 horas en Recojo en Tienda), con bloqueo transaccional ACID en PostgreSQL para evitar sobreventas.\n"
                    + "• Tarifa Mayorista Automática: Al llevar 4 o más unidades del mismo repuesto, el sistema aplica automáticamente el precio por mayor para talleres.\n"
                    + "• Combos Automotrices Multi-Artículo: En nuestro catálogo web puedes adquirir kits de 2, 3 o más repuestos complementarios con descuento conjunto automático.";
            return enrichAndBuild(sessionId, rawMessage, reply, "FAQ_COMMERCIAL_BENEFITS", null, List.of());
        }

        return null;
    }

    private boolean isGreetingOnly(String normalized) {
        String trimmed = normalized != null ? normalized.trim() : "";
        return trimmed.equals("hola") || trimmed.equals("buen dia") || trimmed.equals("buenos dias")
                || trimmed.equals("buenas tardes") || trimmed.equals("buenas noches")
                || trimmed.equals("saludos") || trimmed.equals("buenas") || trimmed.equals("que tal")
                || trimmed.equals("hola que tal") || trimmed.equals("hola buenas") || trimmed.equals("hola buenos dias");
    }

    private ChatbotResponse tryVehicleAndPartSearch(String sessionId, String rawMessage, String normalized) {
        List<VehicleMake> makes = vehicleMakeRepository.findAll();
        List<VehicleModel> models = vehicleModelRepository.findAll();

        VehicleModel detectedModel = models.stream()
                .filter(m -> containsWord(normalized, CatalogService.normalizeText(m.getName())))
                .max(Comparator.comparingInt(m -> m.getName().length()))
                .orElse(null);

        if (detectedModel == null && containsWord(normalized, "probox")) {
            detectedModel = models.stream()
                    .filter(m -> "probox".equalsIgnoreCase(m.getName()))
                    .findFirst()
                    .orElse(null);
        }

        VehicleMake detectedMake = detectedModel != null
                ? detectedModel.getMake()
                : makes.stream()
                    .filter(mk -> containsWord(normalized, CatalogService.normalizeText(mk.getName())))
                    .findFirst()
                    .orElse(null);

        if (detectedMake == null && containsWord(normalized, "probox")) {
            detectedMake = makes.stream()
                    .filter(mk -> "toyota".equalsIgnoreCase(mk.getName()))
                    .findFirst()
                    .orElse(null);
        }

        Integer detectedYear = null;
        Matcher yearMatcher = YEAR_PATTERN.matcher(normalized);
        if (yearMatcher.find()) {
            detectedYear = Integer.parseInt(yearMatcher.group(1));
        }

        // Detect external vehicle make or model (vehicles not present in Asunción's catalog)
        String detectedExternalVehicle = null;
        if (detectedMake == null && detectedModel == null) {
            for (Map.Entry<String, String> entry : EXTERNAL_MODELS.entrySet()) {
                if (containsWord(normalized, entry.getKey())) {
                    detectedExternalVehicle = entry.getValue();
                    break;
                }
            }
            if (detectedExternalVehicle == null) {
                for (Map.Entry<String, String> entry : EXTERNAL_MAKES.entrySet()) {
                    if (containsWord(normalized, entry.getKey())) {
                        detectedExternalVehicle = entry.getValue();
                        break;
                    }
                }
            }
        }

        ChatSessionState activeSession = sessionCache.get(sessionId);
        if (detectedMake == null && detectedModel == null && detectedExternalVehicle == null && activeSession != null && activeSession.getVehicleModelId() != null) {
            boolean hasPartKeywordsInMsg = containsAny(normalized,
                "pastilla", "freno", "disco", "filtro", "aceite", "aire", "combustible", "cabina",
                "amortiguador", "suspension", "embrague", "kit", "bujia", "bobina", "bateria",
                "alternador", "correa", "distribucion", "bomba", "agua", "radiador", "termostato", "sensor", "carburador",
                "ambientador", "ambientadores", "pinito", "little trees", "franela", "franelas", "microfibra", "paño", "paños",
                "silicona", "wd40", "wd-40", "aflojatodo", "contactos", "inyectores", "champu", "shampoo", "cables",
                "pasacorriente", "plumilla", "plumillas", "limpiaparabrisas", "carb cleaner"
            );
            if (hasPartKeywordsInMsg) {
                detectedModel = models.stream()
                        .filter(m -> m.getId().equals(activeSession.getVehicleModelId()))
                        .findFirst()
                        .orElse(null);
                if (detectedModel != null) {
                    detectedMake = detectedModel.getMake();
                    if (detectedYear == null) {
                        detectedYear = activeSession.getVehicleYear();
                    }
                }
            }
        }

        // Extract meaningful part/OEM/SKU keywords excluding detected make/model/year/external and stop words
        Set<String> excludedTokens = new HashSet<>(STOP_WORDS);
        if (detectedMake != null) {
            excludedTokens.addAll(Arrays.asList(CatalogService.normalizeText(detectedMake.getName()).split("\\s+")));
        }
        if (detectedModel != null) {
            excludedTokens.addAll(Arrays.asList(CatalogService.normalizeText(detectedModel.getName()).split("\\s+")));
        }
        if (detectedExternalVehicle != null) {
            excludedTokens.addAll(Arrays.asList(CatalogService.normalizeText(detectedExternalVehicle).split("\\s+")));
        }
        if (detectedYear != null) {
            excludedTokens.add(String.valueOf(detectedYear));
        }
        if (containsWord(normalized, "probox")) {
            excludedTokens.add("probox");
        }

        List<String> partKeywords = Arrays.stream(normalized.replaceAll("[^a-z0-9-]", " ").split("\\s+"))
                .map(String::trim)
                .filter(tok -> tok.length() >= 3 && !excludedTokens.contains(tok))
                .toList();

        List<Part> activeParts = partRepository.findByActiveTrueOrderByIdAsc();

        // Direct SKU or OEM match check
        Optional<Part> directCodeMatch = activeParts.stream()
                .filter(p -> (p.getSku() != null && !p.getSku().isBlank() && normalized.contains(p.getSku().toLowerCase()))
                        || (p.getOemCode() != null && !p.getOemCode().isBlank() && normalized.contains(p.getOemCode().toLowerCase())))
                .findFirst();
        if (directCodeMatch.isPresent()) {
            PartResponse pr = catalogService.toPartResponse(directCodeMatch.get());
            String oemLabel = (pr.oemCode() != null && !pr.oemCode().isBlank()) ? pr.oemCode() : "S/N";
            String reply = String.format(
                    "Encontré el repuesto exacto %s (SKU: %s | OEM: %s, Marca: %s): precio S/ %.2f y stock actual de %d unidades.",
                    pr.name(), pr.sku(), oemLabel, pr.manufacturerBrand(), pr.salePrice(), pr.stockQuantity()
            );
            return enrichAndBuild(sessionId, rawMessage, reply, "VEHICLE_FITMENT_SEARCH", null, List.of(pr));
        }

        // --- GUARDRAIL CONTRA MARCAS O MODELOS DE VEHÍCULOS INEXISTENTES / INVENTADOS (ej. "Hyundai Fenec", "Toyota Goku", "auto Fenec") ---
        Set<String> validAutomotiveVocabulary = buildValidCatalogAndAutomotiveVocabulary(activeParts);
        List<String> unknownVehicleTokens = partKeywords.stream()
                .filter(tok -> !isKnownCatalogOrAutomotiveTerm(tok, validAutomotiveVocabulary))
                .toList();

        if (!unknownVehicleTokens.isEmpty()) {
            String unknownLabel = String.join(" ", unknownVehicleTokens.stream()
                    .map(t -> t.substring(0, 1).toUpperCase(Locale.ROOT) + t.substring(1))
                    .toList());

            if (detectedMake != null && detectedModel == null) {
                String makeName = detectedMake.getName();
                String supportedModels = models.stream()
                        .filter(m -> m.getMake() != null && m.getMake().getId().equals(detectedMake.getId()))
                        .map(VehicleModel::getName)
                        .distinct()
                        .reduce((a, b) -> a + ", " + b)
                        .orElse("modelos comerciales registrados");
                String fakeModelReply = String.format(
                        "Aclaración técnica automotriz: El modelo \"%s %s\" no existe en el mercado automotor ni se encuentra registrado en nuestro catálogo técnico. Para la marca %s, en Autopartes Asunción contamos únicamente con repuestos compatibles para los modelos reales: %s. Por favor, verifica el modelo exacto de tu vehículo antes de realizar la compra.",
                        makeName, unknownLabel, makeName, supportedModels
                );
                return enrichAndBuild(sessionId, rawMessage, fakeModelReply, "NON_EXISTENT_VEHICLE_TRAP", null, List.of());
            }

            if (detectedMake == null && detectedModel == null && detectedExternalVehicle == null) {
                String supportedMakes = makes.stream()
                        .map(VehicleMake::getName)
                        .distinct()
                        .reduce((a, b) -> a + ", " + b)
                        .orElse("Toyota, Nissan, Hyundai, Kia, Mitsubishi, Isuzu, Hino, Volvo y Scania");
                String fakeMakeReply = String.format(
                        "Aclaración técnica automotriz: La marca o modelo de vehículo \"%s\" no existe en el parque automotor ni figura en nuestro catálogo técnico. En Autopartes Asunción comercializamos repuestos certificados para vehículos reales de las marcas: %s. Por favor, indícame una marca y modelo válido para recomendarte la pieza exacta.",
                        unknownLabel, supportedMakes
                );
                return enrichAndBuild(sessionId, rawMessage, fakeMakeReply, "NON_EXISTENT_VEHICLE_TRAP", null, List.of());
            }
        }

        // --- CASE A: ELECTRIC VEHICLE TRAP DISARMING (Tesla, BYD electric, Leaf, etc.) ---
        boolean isElectricVehicle = (detectedExternalVehicle != null && containsAny(detectedExternalVehicle.toLowerCase(), "tesla", "byd"))
                || containsAny(normalized, "tesla", "model 3", "model y", "model s", "model x", "electrico", "electrica", "leaf", "zoe", "bolt");
        boolean isIgnitionOrCombustionPart = containsAny(normalized, "bujia", "bujias", "bobina", "bobinas", "delco", "distribuidor", "chispa", "spark plug", "carburador", "escape", "tubo escape", "silenciador");
        boolean isEngineOilQuery = containsAny(normalized, "aceite", "lubricante", "5w-30", "10w-40", "15w-40", "20w-50")
                && !containsAny(normalized, "caja", "transmision", "transmisión", "frenos", "freno", "filtro");
        boolean isUniversalQuery = containsAny(normalized, "foco", "focos", "h4", "h7", "refrigerante", "coolant", "dot 4", "dot4", "liquido de freno", "liquido frenos", "plumilla", "plumillas", "limpiaparabrisas", "fusible", "fusibles");

        if (isElectricVehicle && (isIgnitionOrCombustionPart || isEngineOilQuery)) {
            String trapMsg = String.format(
                    "Aclaración técnica automotriz: El **%s** es un vehículo 100%% eléctrico (BEV) propulsado por baterías y motores de corriente alterna.\n\n"
                    + "Por su concepción tecnológica, **no cuenta con motor de combustión interna**, por lo que **no utiliza bujías de encendido, bobinas de ignición, aceite de motor, filtros de combustible ni sistema de escape**.\n\n"
                    + "En Repuestos Asunción podemos suministrarte consumibles compatibles de mantenimiento como líquido de frenos sintético Bosch DOT 4 o plumillas limpiaparabrisas.",
                    detectedExternalVehicle != null ? detectedExternalVehicle : "vehículo eléctrico"
            );
            return enrichAndBuild(sessionId, rawMessage, trapMsg, "ELECTRIC_VEHICLE_TRAP", null, List.of());
        }

        // --- CASE B: EXTERNAL VEHICLE (NOT IN LOCAL CATALOG) HANDLING ---
        if (detectedExternalVehicle != null) {
            String extDesc = detectedYear != null ? detectedExternalVehicle + " (" + detectedYear + ")" : detectedExternalVehicle;

            // B.1: If asking for motor oil for external vehicle -> Recommend SAE 5W-30 API SP standard
            if (isEngineOilQuery) {
                PartResponse oilPart = catalogService.toPartResponse(
                        activeParts.stream().filter(p -> p.getId() == 8).findFirst().orElse(null)
                );
                List<PartResponse> oilList = oilPart != null ? List.of(oilPart) : List.of();
                String oilMsg = String.format(
                        "Para **%s**, la lubricación de motor se rige por especificaciones técnicas internacionales de viscosidad SAE y norma API (habitualmente SAE 5W-30 API SN/SP para vehículos modernos a gasolina).\n\n"
                        + "En almacén disponemos de la mejor opción 100%% sintética que cumple y supera los estándares API SP / ILSAC GF-6:\n"
                        + "• **Aceite Sintético de Motor Castrol EDGE 5W-30 Titanium FST 4L** (Castrol | OEM: `EDGE-5W30-4L`) — **S/ 185.00** | Stock: **50 und.**\n\n"
                        + "*(Recomendamos verificar la viscosidad recomendada en el tapón de aceite o manual de tu %s)*.",
                        extDesc, detectedExternalVehicle
                );
                return enrichAndBuild(sessionId, rawMessage, oilMsg, "EXTERNAL_VEHICLE_OIL_SPEC", null, oilList);
            }

            // B.2: If asking for standard universal parts (coolant, bulbs, brake fluid)
            if (isUniversalQuery) {
                List<PartResponse> universalParts = activeParts.stream()
                        .filter(p -> p.getId() == 1 || p.getId() == 5 || p.getId() == 27)
                        .map(catalogService::toPartResponse)
                        .toList();
                StringBuilder sb = new StringBuilder();
                sb.append(String.format("Para **%s**, aunque no manejamos componentes mecánicos específicos de esa marca, disponemos de insumos y consumibles universales estándar 100%% compatibles:\n", extDesc));
                for (PartResponse p : universalParts) {
                    String oemLabel = (p.oemCode() != null && !p.oemCode().isBlank()) ? p.oemCode() : "S/N";
                    sb.append(String.format("• **%s** (%s | OEM: `%s`) — **S/ %.2f** | Stock: **%d und.**\n",
                            p.name(), p.manufacturerBrand(), oemLabel, p.salePrice(), p.stockQuantity()));
                }
                sb.append("\nPuedes agregarlos directamente al carrito si necesitas reposición de fluidos o iluminación.");
                return enrichAndBuild(sessionId, rawMessage, sb.toString(), "EXTERNAL_VEHICLE_UNIVERSAL_PARTS", null, universalParts);
            }

            // B.3: Specific mechanical part (brakes, suspension, timing, clutch, etc.) -> HONEST STATEMENT
            String kw = !partKeywords.isEmpty() ? String.join(", ", partKeywords) : "repuestos mecánicos específicos";
            String noStockExternalMsg = String.format(
                    "Aclaración de catálogo: Actualmente en Repuestos Asunción no contamos con stock local de **%s** específicos para **%s**.\n\n"
                    + "Nuestro almacén está especializado en repuestos certificados para las marcas de mayor circulación en Perú: **Toyota, Nissan, Hyundai, Kia, Isuzu, Mitsubishi, Hino, Volvo y Scania**.\n\n"
                    + "💡 **¿Cómo podemos ayudarte?**\n"
                    + "• Si cuentas con el **número de parte OEM** de tu pieza o nos traes la muestra física a nuestra sede en Lima, podemos verificar compatibilidad cruzada de fábrica.\n"
                    + "• También gestionamos cotizaciones e importación bajo pedido.",
                    kw, extDesc
            );
            return enrichAndBuild(sessionId, rawMessage, noStockExternalMsg, "EXTERNAL_VEHICLE_NOT_IN_CATALOG", null, List.of());
        }

        boolean hasVehicleContext = detectedMake != null || detectedModel != null || detectedYear != null;
        boolean hasPartSymptomKeywords = containsAny(normalized,
                "pastilla", "freno", "disco", "filtro", "aceite", "aire", "combustible", "cabina",
                "amortiguador", "suspension", "embrague", "kit", "bujia", "bobina", "bateria",
                "alternador", "correa", "distribucion", "bomba", "agua", "radiador", "termostato", "sensor", "carburador",
                "ambientador", "ambientadores", "pinito", "little trees", "franela", "franelas", "microfibra", "paño", "paños",
                "silicona", "wd40", "wd-40", "aflojatodo", "contactos", "inyectores", "champu", "shampoo", "cables",
                "pasacorriente", "plumilla", "plumillas", "limpiaparabrisas", "carb cleaner"
        );

        if (!hasVehicleContext && !hasPartSymptomKeywords) {
            return null;
        }

        // --- DISARM MECHANICAL AND ARCHITECTURAL TRAPS IMMEDIATELY ---
        boolean isDieselVehicle = (detectedMake != null && containsAny(CatalogService.normalizeText(detectedMake.getName()), "scania", "volvo", "hino", "isuzu"))
                || (detectedModel != null && containsAny(CatalogService.normalizeText(detectedModel.getName()), "dutro", "forward", "r-series", "fh", "npr"));
        boolean isIgnitionPart = containsAny(normalized, "bujia", "bujias", "bobina", "bobinas", "delco", "distribuidor", "chispa", "spark plug");
        boolean isCarburetor = containsAny(normalized, "carburador", "carburadores");

        if (isDieselVehicle && isIgnitionPart) {
            String vehicleDesc = buildVehicleDescription(detectedMake, detectedModel, detectedYear);
            String trapMsg = String.format(
                    "Aclaración técnica automotriz: Los camiones y unidades de transporte pesado **%s** cuentan con motorización diésel (ignición por compresión) y **no utilizan bujías de encendido a chispa ni bobinas**.\n\n"
                    + "Si buscas mantenimiento para esta unidad, disponemos de repuestos compatibles certificados en almacén:\n"
                    + "• **Aceite Diésel Heavy Duty Mobil Delvac 15W-40 1 Galón** (S/ 135.00)\n"
                    + "• **Arrancador Heavy Duty 24V 5.5kW Bosch** (S/ 1,250.00)\n"
                    + "• **Filtros de Petróleo Diésel Common-Rail**",
                    vehicleDesc
            );
            return enrichAndBuild(sessionId, rawMessage, trapMsg, "MECHANICAL_INCOMPATIBILITY_TRAP", null, List.of());
        }

        if (isCarburetor && (hasVehicleContext || containsAny(normalized, "yaris", "corolla", "hilux", "accent", "rio", "sentra", "frontier"))) {
            String vehicleDesc = hasVehicleContext ? buildVehicleDescription(detectedMake, detectedModel, detectedYear) : "modernos de inyección";
            String trapMsg = String.format(
                    "Aclaración técnica automotriz: Los vehículos **%s** cuentan con sistemas de inyección electrónica (EFI / Common-Rail) y **no utilizan carburador**.\n\n"
                    + "Si necesitas afinar el sistema de admisión o encendido, disponemos de bujías Laser Iridium NGK, bobinas de ignición, filtros e inyectores.",
                    vehicleDesc
            );
            return enrichAndBuild(sessionId, rawMessage, trapMsg, "MECHANICAL_INCOMPATIBILITY_TRAP", null, List.of());
        }

        final Long makeId = detectedMake != null ? detectedMake.getId() : null;
        final Long modelId = detectedModel != null ? detectedModel.getId() : null;
        final Integer yearFilter = detectedYear;

        List<Part> fitmentFiltered = activeParts.stream()
                .filter(p -> {
                    if (!hasVehicleContext) {
                        return true;
                    }
                    return p.getCompatibilities().stream().anyMatch(c -> {
                        boolean mkOk = makeId == null || c.getVehicleModel().getMake().getId().equals(makeId);
                        boolean mdOk = modelId == null || c.getVehicleModel().getId().equals(modelId);
                        boolean yrOk = yearFilter == null || (c.getYearStart() <= yearFilter && c.getYearEnd() >= yearFilter);
                        return mkOk && mdOk && yrOk;
                    });
                })
                .toList();

        // Intelligent Brand vs Component Isolation
        Set<String> knownBrands = Set.of(
                "bosch", "brembo", "denso", "mann", "kyb", "gates", "aisin",
                "ngk", "castrol", "mobil", "prestone", "valeo", "monroe", "bando", "555",
                "sonax", "wd-40", "wd40", "stp", "3m"
        );

        String requestedBrand = partKeywords.stream()
                .filter(knownBrands::contains)
                .findFirst()
                .orElse(null);

        List<String> componentKeywords = partKeywords.stream()
                .filter(k -> !knownBrands.contains(k))
                .toList();

        String vehicleDesc = buildVehicleDescription(detectedMake, detectedModel, detectedYear);

        List<Part> matched = List.of();
        List<Part> alternativeBrandParts = List.of();

        if (requestedBrand != null) {
            // First attempt: exact match on both brand AND component
            matched = fitmentFiltered.stream()
                    .filter(p -> matchesStemmedKeywords(p, List.of(requestedBrand))
                            && (componentKeywords.isEmpty() || matchesStemmedKeywords(p, componentKeywords)))
                    .toList();

            // If brand not found, but we have alternative certified brands for the same component on this vehicle:
            if (matched.isEmpty() && !componentKeywords.isEmpty()) {
                alternativeBrandParts = fitmentFiltered.stream()
                        .filter(p -> matchesStemmedKeywords(p, componentKeywords))
                        .toList();
            }
        } else if (!partKeywords.isEmpty()) {
            // Filter by component keywords without random vehicle fallback
            matched = fitmentFiltered.stream()
                    .filter(p -> matchesStemmedKeywords(p, partKeywords))
                    .toList();
        } else {
            matched = fitmentFiltered;
        }

        // --- AUTOMOTIVE SEMANTIC DISCRIMINATION (Specific Filter Types, Liquid Oils, Transmission, Gasoline vs Heavy Diesel) ---
        boolean isLookingForOilFilter = containsAny(normalized, "filtro de aceite", "filtro aceite", "filtro para aceite");
        boolean isLookingForAirFilter = containsAny(normalized, "filtro de aire", "filtro aire", "filtro para aire") && !containsAny(normalized, "cabina", "antipolen");
        boolean isLookingForCabinFilter = containsAny(normalized, "filtro de cabina", "filtro cabina", "filtro antipolen", "filtro de aire acondicionado");
        boolean isLookingForFuelFilter = containsAny(normalized, "filtro de combustible", "filtro de petroleo", "filtro petroleo", "filtro diesel", "filtro gasolina");
        boolean isLookingForAnyFilter = containsAny(normalized, "filtro", "filtros");
        boolean isLookingForLiquidOil = !isLookingForAnyFilter && containsAny(normalized, "aceite", "aceites", "lubricante", "lubricantes", "sintetico", "semisintetico", "mineral");
        boolean isLookingForTransmission = containsAny(normalized, "caja", "transmision", "transmisión", "caja de cambios", "caja cambios", "diferencial", "corona", "mecanica", "automatica");
        boolean isGasolinePassengerVehicle = (detectedModel != null && containsAny(CatalogService.normalizeText(detectedModel.getName()), "probox", "yaris", "corolla", "accent", "rio", "tiida", "sentra", "versa", "picanto", "cerato", "elantra", "caldina"))
                || (detectedMake != null && !isDieselVehicle);
        boolean isAskingRecommendation = containsAny(normalized,

                "recomiendas", "recomiendame", "recomendar", "cual me recomiendas", "cual elijo",

                "cual compro", "cual es mejor", "la mejor", "el mejor", "solo 1", "solo uno",

                "dame el mejor", "dame la mejor", "le hace", "le queda", "le calza", "le da",

                "le sirve", "cual le hace", "que le hace", "cual le queda", "que filtro", "que pastilla"

        );
        boolean isAccessoryQuery = containsAny(normalized, "articulo", "articulos", "accesorio", "accesorios", "cuidado", "limpieza", "estetica", "ambientador", "ambientadores", "franela", "franelas", "silicona", "shampoo");

        // 0. If user specifically asks for accessories / car care articles (franelas, ambientadores, ceras, WD-40, silicone, etc.):
        if (isAccessoryQuery && !isLookingForAnyFilter && !isLookingForLiquidOil) {
            matched = activeParts.stream()
                    .filter(p -> {
                        String n = p.getName().toLowerCase();
                        return n.contains("ambientador") || n.contains("franela") || n.contains("wd-40") || n.contains("wd40")
                                || n.contains("silicona") || n.contains("shampoo") || n.contains("plumilla")
                                || n.contains("limpiador") || n.contains("desengrasante") || n.contains("cable")
                                || (p.getCategory() != null && "ACCESORIOS".equalsIgnoreCase(p.getCategory().getCode()))
                                || (p.getCategory() != null && p.getCategory().getId() == 8L);
                    })
                    .sorted(Comparator.comparing(Part::getStockQuantity, Comparator.reverseOrder()))
                    .toList();

            if (matched.isEmpty()) {
                matched = fitmentFiltered;
            }
        }
        // 1. Oil Filter search: match ONLY genuine oil filters
        else if (isLookingForOilFilter) {
            matched = fitmentFiltered.stream()
                    .filter(p -> {
                        String name = p.getName().toLowerCase();
                        return name.contains("filtro") && name.contains("aceite");
                    })
                    .toList();
        }
        // 2. Engine Air Filter search: match ONLY engine air filters
        else if (isLookingForAirFilter) {
            matched = fitmentFiltered.stream()
                    .filter(p -> {
                        String name = p.getName().toLowerCase();
                        return name.contains("filtro") && name.contains("aire") && !name.contains("cabina") && !name.contains("antipolen");
                    })
                    .toList();
        }
        // 3. Cabin Air Filter search: match ONLY cabin/antipollen filters
        else if (isLookingForCabinFilter) {
            matched = fitmentFiltered.stream()
                    .filter(p -> {
                        String name = p.getName().toLowerCase();
                        return name.contains("cabina") || name.contains("antipolen");
                    })
                    .toList();
        }
        // 4. Fuel / Diesel Filter search
        else if (isLookingForFuelFilter) {
            matched = fitmentFiltered.stream()
                    .filter(p -> {
                        String name = p.getName().toLowerCase();
                        return name.contains("filtro") && (name.contains("combustible") || name.contains("petroleo") || name.contains("petróleo") || name.contains("diesel") || name.contains("gasolina"));
                    })
                    .toList();
        }
        // 5. Generic filter query without specific subtype
        else if (isLookingForAnyFilter) {
            matched = fitmentFiltered.stream()
                    .filter(p -> p.getName().toLowerCase().contains("filtro"))
                    .toList();
        }
        // 6. Liquid motor oil (excluding physical filters, cloths, accessories, and transmission fluids)
        else if (isLookingForLiquidOil) {
            matched = fitmentFiltered.stream()
                    .filter(p -> {
                        String name = p.getName().toLowerCase();
                        boolean isFilter = name.contains("filtro");
                        boolean isAccessoryOrCleaner = name.contains("franela") || name.contains("paño") || name.contains("microfibra")
                                || name.contains("limpiador") || name.contains("cleaner") || name.contains("desengrasante")
                                || name.contains("aflojatodo") || name.contains("silicona") || name.contains("shampoo")
                                || name.contains("champú") || name.contains("cera") || name.contains("ambientador")
                                || name.contains("tratamiento") || name.contains("aditivo") || name.contains("cable")
                                || name.contains("compresor") || name.contains("gata") || name.contains("pastilla") || name.contains("freno");
                        return (name.contains("aceite") || name.contains("lubricante") || p.getCategory().getId() == 2L)
                                && !isFilter && !isAccessoryOrCleaner;
                    })
                    .toList();

            if (!isLookingForTransmission) {
                matched = matched.stream()
                        .filter(p -> !p.getName().toLowerCase().contains("transmisión")
                                && !p.getName().toLowerCase().contains("transmision")
                                && !p.getName().toLowerCase().contains("atf")
                                && !p.getName().toLowerCase().contains("75w-90")
                                && !p.getName().toLowerCase().contains("80w-90"))
                        .toList();
            }

            if (isGasolinePassengerVehicle) {
                matched = matched.stream()
                        .filter(p -> !p.getName().toLowerCase().contains("diésel")
                                && !p.getName().toLowerCase().contains("diesel")
                                && !p.getName().toLowerCase().contains("delvac")
                                && !p.getName().toLowerCase().contains("15w-40"))
                        .sorted((a, b) -> {
                            boolean aIs5w30 = a.getName().toLowerCase().contains("5w-30");
                            boolean bIs5w30 = b.getName().toLowerCase().contains("5w-30");
                            if (aIs5w30 && !bIs5w30) return -1;
                            if (!aIs5w30 && bIs5w30) return 1;
                            return 0;
                        })
                        .toList();
            } else if (isDieselVehicle) {
                matched = matched.stream()
                        .filter(p -> p.getName().toLowerCase().contains("diésel")
                                || p.getName().toLowerCase().contains("diesel")
                                || p.getName().toLowerCase().contains("15w-40")
                                || p.getName().toLowerCase().contains("delvac"))
                        .toList();
            }
        }
        // 7. General vehicle catalog search (when no specific component keyword was provided):
        else if (partKeywords.isEmpty() && !isAccessoryQuery) {
            matched = fitmentFiltered.stream()
                    .sorted(Comparator.comparingInt(this::getVehiclePartPriority)
                            .thenComparing(Part::getStockQuantity, Comparator.reverseOrder()))
                    .toList();
        }

        // SCENARIO 1: Alternative Brand Recommendation (Requested brand not in stock, but certified alternative exists)
        if (matched.isEmpty() && !alternativeBrandParts.isEmpty()) {
            List<PartResponse> altSuggested = alternativeBrandParts.stream()
                    .sorted(Comparator.comparing(Part::getStockQuantity, Comparator.reverseOrder()))
                    .limit(isAskingRecommendation ? 1 : 4)
                    .map(catalogService::toPartResponse)
                    .toList();

            String brandLabel = requestedBrand.substring(0, 1).toUpperCase() + requestedBrand.substring(1);
            String compLabel = String.join(" ", componentKeywords);
            StringBuilder sb = new StringBuilder();
            sb.append(String.format("Por el momento no contamos con %s de la marca %s para %s en almacén.\n\n", compLabel, brandLabel, vehicleDesc));
            sb.append(String.format("Sin embargo, te recomendamos nuestra opción 100%% compatible y certificada de equipo original:\n"));
            for (PartResponse p : altSuggested) {
                String oemLabel = (p.oemCode() != null && !p.oemCode().isBlank()) ? p.oemCode() : "S/N";
                sb.append(String.format("• %s (%s | OEM: %s) — S/ %.2f | Stock: %d und.\n",
                        p.name(), p.manufacturerBrand(), oemLabel, p.salePrice(), p.stockQuantity()));
            }
            sb.append("\nCumple rigurosamente con los estándares y tolerancias del fabricante para tu vehículo.");
            return enrichAndBuild(sessionId, rawMessage, sb.toString(), "BRAND_ALTERNATIVE_RECOMMENDATION", null, altSuggested);
        }

        Comparator<Part> partComparator;
        if (isAccessoryQuery) {
            partComparator = Comparator.comparing(Part::getStockQuantity, Comparator.reverseOrder());
        } else if (partKeywords.isEmpty()) {
            partComparator = Comparator.comparingInt(this::getVehiclePartPriority)
                    .thenComparing(Part::getStockQuantity, Comparator.reverseOrder());
        } else {
            partComparator = Comparator.comparing(Part::getStockQuantity, Comparator.reverseOrder());
        }

        int maxLimit = isAskingRecommendation ? 1 : 5;
        List<PartResponse> suggested = matched.stream()
                .sorted(partComparator)
                .limit(maxLimit)
                .map(catalogService::toPartResponse)
                .toList();

        // SCENARIO 2: No exact match for the component requested
        if (suggested.isEmpty()) {
            if (hasVehicleContext && !partKeywords.isEmpty()) {
                String requestedItemLabel;
                if (isLookingForOilFilter) {
                    requestedItemLabel = "filtro de aceite";
                } else if (isLookingForAirFilter) {
                    requestedItemLabel = "filtro de aire de motor";
                } else if (isLookingForCabinFilter) {
                    requestedItemLabel = "filtro de cabina";
                } else if (isLookingForFuelFilter) {
                    requestedItemLabel = "filtro de combustible";
                } else if (isLookingForLiquidOil) {
                    requestedItemLabel = "aceite de motor";
                } else {
                    requestedItemLabel = String.join(" ", partKeywords);
                }

                List<Part> storeWideMatches = activeParts.stream()
                        .filter(p -> matchesStemmedKeywords(p, partKeywords))
                        .limit(3)
                        .toList();

                StringBuilder noMatchSb = new StringBuilder();
                noMatchSb.append(String.format("Por el momento no disponemos de %s compatible con %s en almacén.", requestedItemLabel, vehicleDesc));

                if (!storeWideMatches.isEmpty()) {
                    noMatchSb.append(String.format("\n\nSin embargo, en nuestro catálogo general contamos con estos %s certificados disponibles:\n", requestedItemLabel));
                    for (Part p : storeWideMatches) {
                        PartResponse pr = catalogService.toPartResponse(p);
                        String oem = (pr.oemCode() != null && !pr.oemCode().isBlank()) ? pr.oemCode() : "S/N";
                        noMatchSb.append(String.format("• %s (%s | OEM: %s) — S/ %.2f | Stock: %d und.\n",
                                pr.name(), pr.manufacturerBrand(), oem, pr.salePrice(), pr.stockQuantity()));
                    }
                    noMatchSb.append("\nSi buscas para otro vehículo, por favor indícanos la marca, modelo y año.");
                    return enrichAndBuild(sessionId, rawMessage, noMatchSb.toString(), "VEHICLE_FITMENT_SEARCH", null, storeWideMatches.stream().map(catalogService::toPartResponse).toList());
                } else {
                    noMatchSb.append(" En nuestro catálogo para este modelo disponemos de sistemas de frenos, suspensión, distribución y lubricación.");
                    return enrichAndBuild(sessionId, rawMessage, noMatchSb.toString(), "VEHICLE_FITMENT_SEARCH", null, List.of());
                }
            } else if (hasVehicleContext) {
                String noMatchMsg = String.format("Por el momento no encontré repuestos con stock exacto para %s con ese criterio específico.", vehicleDesc);
                return enrichAndBuild(sessionId, rawMessage, noMatchMsg, "VEHICLE_FITMENT_SEARCH", null, List.of());
            } else {
                String noMatchMsg = "No encontré repuestos que coincidan exactamente con esa descripción. Prueba indicándome la marca, modelo y año de tu vehículo (ej. Toyota Hilux, Probox o Nissan Frontier).";
                return enrichAndBuild(sessionId, rawMessage, noMatchMsg, "VEHICLE_FITMENT_SEARCH", null, List.of());
            }
        }

        StringBuilder sb = new StringBuilder();
        if (hasVehicleContext) {
            if (isAskingRecommendation) {
                if (isLookingForOilFilter) {
                    sb.append(String.format("Para tu %s, el filtro de aceite exacto y recomendado técnicamente es:\n", vehicleDesc));
                } else if (isLookingForAirFilter) {
                    sb.append(String.format("Para tu %s, el filtro de aire de motor recomendado técnicamente es:\n", vehicleDesc));
                } else if (isLookingForCabinFilter) {
                    sb.append(String.format("Para tu %s, el filtro de cabina antipolen recomendado es:\n", vehicleDesc));
                } else if (isLookingForLiquidOil) {
                    sb.append(String.format("Para tu %s, el lubricante de motor 100%% recomendado es:\n", vehicleDesc));
                } else {
                    sb.append(String.format("Para tu %s, la mejor opción recomendada en almacén es:\n", vehicleDesc));
                }
            } else if (isAccessoryQuery) {
                sb.append(String.format("Para tu %s, disponemos de los siguientes artículos y accesorios de cuidado automotriz en almacén:\n", vehicleDesc));
            } else {
                if (isLookingForOilFilter) {
                    sb.append(String.format("Para %s, encontré %d filtro(s) de aceite compatible(s) en almacén:\n", vehicleDesc, suggested.size()));
                } else if (isLookingForAirFilter) {
                    sb.append(String.format("Para %s, encontré %d filtro(s) de aire de motor en almacén:\n", vehicleDesc, suggested.size()));
                } else if (isLookingForCabinFilter) {
                    sb.append(String.format("Para %s, encontré %d filtro(s) de cabina en almacén:\n", vehicleDesc, suggested.size()));
                } else if (isLookingForLiquidOil) {
                    sb.append(String.format("Para %s, encontré %d lubricante(s) de motor en almacén:\n", vehicleDesc, suggested.size()));
                } else {
                    sb.append(String.format("Para %s, contamos con estos repuestos certificados y consumibles compatibles en almacén:\n", vehicleDesc));
                }
            }
        } else {
            sb.append(String.format("Encontré %d repuesto(s) en almacén:\n", suggested.size()));
        }

        for (PartResponse p : suggested) {
            String oemLabel = (p.oemCode() != null && !p.oemCode().isBlank()) ? p.oemCode() : "S/N";
            sb.append(String.format("• %s (%s | OEM: %s) — S/ %.2f | Stock: %d und.\n",
                    p.name(), p.manufacturerBrand(), oemLabel, p.salePrice(), p.stockQuantity()));
        }

        if (isAskingRecommendation) {
            if (isLookingForOilFilter) {
                sb.append("\nCuenta con válvula de retención y medio filtrante sintético de microfibra diseñado para proteger el motor y tolerancias VVT-i.");
            } else if (isLookingForLiquidOil && isGasolinePassengerVehicle) {
                sb.append("\nEspecificación SAE 5W-30 sintético con norma API SP para máxima protección del motor en frío y en ciudad.");
            }
        }

        // Update session cache with vehicle context & suggested parts
        if (sessionId != null && !sessionId.isBlank() && hasVehicleContext) {
            ChatSessionState currentSession = sessionCache.computeIfAbsent(sessionId, k -> new ChatSessionState());
            if (detectedMake != null) {
                currentSession.setVehicleMakeId(detectedMake.getId());
                currentSession.setVehicleMakeName(detectedMake.getName());
            }
            if (detectedModel != null) {
                currentSession.setVehicleModelId(detectedModel.getId());
                currentSession.setVehicleModelName(detectedModel.getName());
            }
            currentSession.setVehicleYear(detectedYear);
            currentSession.setVehicleDesc(vehicleDesc);
            currentSession.setGasoline(isGasolinePassengerVehicle);
            currentSession.setDiesel(isDieselVehicle);
            currentSession.setElectric(isElectricVehicle);
            currentSession.setLastSuggestedParts(suggested);
            currentSession.setLastUpdated(Instant.now());
        }

        return enrichAndBuild(sessionId, rawMessage, sb.toString(), "VEHICLE_FITMENT_SEARCH", null, suggested);
    }

    private ChatbotResponse enrichAndBuild(
            String sessionId,
            String userMessage,
            String deterministicReply,
            String intent,
            OrderResponse trackedOrder,
            List<PartResponse> suggestedParts
    ) {
        String finalReply = deterministicReply;
        String engine = "HYBRID_DB";

        // Save suggested parts in session if present
        if (sessionId != null && !sessionId.isBlank() && suggestedParts != null && !suggestedParts.isEmpty()) {
            ChatSessionState currentSession = sessionCache.computeIfAbsent(sessionId, k -> new ChatSessionState());
            currentSession.setLastSuggestedParts(suggestedParts);
            currentSession.setLastUpdated(Instant.now());
        }

        if (!geminiApiKey.isEmpty() && (intent == null || (!intent.endsWith("_TRAP") && !"EXTERNAL_VEHICLE_NOT_IN_CATALOG".equals(intent)))) {
            String geminiText = callGeminiWithContext(userMessage, deterministicReply);
            if (geminiText != null && !geminiText.isBlank()) {
                finalReply = geminiText.trim();
                engine = "HYBRID_DB_PLUS_GEMINI";
            }
        } else {
            finalReply = cleanAiResponse(deterministicReply);
        }

        return new ChatbotResponse(
                sessionId,
                finalReply,
                intent,
                engine,
                Instant.now(),
                trackedOrder,
                suggestedParts,
                DEFAULT_QUICK_REPLIES
        );
    }

    private String callGeminiWithContext(String userMessage, String dbContext) {
        if (geminiApiKey == null || geminiApiKey.isBlank()) {
            return null;
        }
        try {
            String prompt = """
                    Eres el asesor técnico y especialista automotriz oficial de "Repuestos Automotrices Asunción" en Lima, Perú.
                    Tu objetivo es responder de forma concisa, profesional y directa a la consulta del cliente.

                    DIRECTRICES OBLIGATORIAS:
                    1. BREVEDAD Y PRECISIÓN: Responde en MÁXIMO 50 a 70 palabras. Ve al grano con claridad técnica y comercial.
                    2. RECOMENDACIÓN PUNTUAL: Si el cliente pide un repuesto específico de los DATOS OFICIALES DE ALMACÉN, recomienda exactamente el repuesto disponible con su marca, código OEM, precio en Soles y stock.
                    3. CONOCIMIENTO AUTOMOTRIZ Y DIAGNÓSTICO: Responde con autoridad técnica cualquier pregunta sobre mecánica automotriz, mantenimiento preventivo, viscosidades SAE/API, líquido de frenos DOT, diagnóstico de fallas (ruidos, humo, temperatura, vibraciones, frenos, suspensión, embrague) y diferencias de componentes.
                    4. FORMATO: TOTALMENTE PROHIBIDO USAR ASTERISCOS (**) O MARCAS MARKDOWN. Escribe en texto limpio.
                    5. PROHIBIDO USAR EMOJIS.
                    6. DETECCIÓN DE PREGUNTAS TRAMPA:
                       - Si preguntan por bujías de chispa, bobinas o carburador para motores diésel (Scania, Volvo, Hino, Isuzu o camionetas diésel): Aclara que los motores diésel encienden por compresión de aire y no usan bujías de chispa ni bobinas.
                       - Si preguntan por aceite de motor, filtros de combustible, bujías, embrague o escape para autos 100% eléctricos (Tesla, BYD, Leaf): Aclara que un vehículo eléctrico no tiene motor de combustión interna.
                       - Si cruzan una marca con el modelo de otra marca (ej. Hyundai Hilux o Toyota Civic): Corrige amablemente indicando qué fabricante produce realmente ese modelo.
                       - Si preguntan por años imposibles (ej. 2030 o 1920) o vehículos fuera del rubro (motos, bicicletas, aviones): Acláralo con precisión técnica.
                    7. REGLAS OFICIALES DE AUTOPARTES ASUNCIÓN:
                       - Sede única: Av. Santa Ana 441, Santa Anita, Lima (R.U.C. 10414686867). Horario: Lunes a Sábado de 8:00 a.m. a 8:00 p.m.
                       - Cobertura de delivery: Radio de 6.0 km en Lima Este (Santa Anita, Ate-Vitarte, La Molina, El Agustino, San Luis y SJL Sur) con flota motorizada propia para entregas express en 20 a 45 minutos.
                       - Tarifas Fijas de Delivery: Zona Cercana (Santa Anita, hasta 2.5 km) tiene tarifa fija de S/ 8.00 y Delivery GRATIS en compras desde S/ 200.00. Zona Lejana / Aledañas (2.5 a 6.0 km) tiene tarifa fija de S/ 15.00 y Delivery GRATIS en compras mayores desde S/ 450.00. Recojo en Tienda es 100% Gratis (reserva por 48 horas).
                       - Seguridad Antifraude: Código PIN de 4 dígitos (enviado al correo y panel del cliente, con bloqueo de 5 minutos tras 3 intentos fallidos) y validación de DNI de 8 dígitos en RENIEC. Si en Recojo en Tienda el titular no puede ir, puede encargar a otra persona dándole el PIN de 4 dígitos y esa persona presenta su propio DNI en mostrador.
                       - Beneficios y Pagos: Tarifa mayorista automática desde 4 unidades, combos de 2, 3 o más artículos, reserva temporal en vivo por 10 min (estado RESERVADO y bloqueo ACID en PostgreSQL), pagos con Culqi, Yape, Plin, Efectivo y POS. Boleta PDF y Proforma PDF + Factura SUNAT por WhatsApp (precios incluyen 18% IGV).
                    8. SEGUIMIENTO DE PEDIDOS: Si preguntan por rastreo GPS en vivo de un pedido ASN-2026-XXXX, indícales consultar la sección "Seguimiento" (/track) del menú superior.




                    DATOS OFICIALES DE ALMACÉN:
                    {{DB_CONTEXT}}

                    CONSULTA DEL CLIENTE:
                    {{USER_MESSAGE}}

                    Responde en texto plano, sin asteriscos y sin emojis.
                    """
                    .replace("{{DB_CONTEXT}}", dbContext != null ? dbContext : "")
                    .replace("{{USER_MESSAGE}}", userMessage != null ? userMessage : "");

            Map<String, Object> payload = Map.of(
                    "contents", List.of(Map.of(
                            "parts", List.of(Map.of("text", prompt))
                    ))
            );
            String jsonBody = objectMapper.writeValueAsString(payload);

            URI uri = URI.create("https://generativelanguage.googleapis.com/v1beta/models/"
                    + geminiModel + ":generateContent?key=" + geminiApiKey);

            HttpRequest req = HttpRequest.newBuilder(uri)
                    .header("Content-Type", "application/json")
                    .header("x-goog-api-key", geminiApiKey)
                    .timeout(Duration.ofSeconds(20))
                    .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                    .build();

            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() == 200) {
                JsonNode root = objectMapper.readTree(resp.body());
                JsonNode textNode = root.path("candidates").path(0).path("content").path("parts").path(0).path("text");
                if (!textNode.isMissingNode() && !textNode.asText().isBlank()) {
                    return cleanAiResponse(textNode.asText());
                }
            } else {
                String fallbackModel = "gemini-3.5-flash-lite".equalsIgnoreCase(geminiModel) ? "gemini-3.1-flash-lite" : "gemini-3.5-flash-lite";
                log.info("Gemini modelo {} respondió con status {}, intentando fallback a {}", geminiModel, resp.statusCode(), fallbackModel);
                URI fallbackUri = URI.create("https://generativelanguage.googleapis.com/v1beta/models/" + fallbackModel + ":generateContent?key=" + geminiApiKey);
                HttpRequest fallbackReq = HttpRequest.newBuilder(fallbackUri)
                        .header("Content-Type", "application/json")
                        .header("x-goog-api-key", geminiApiKey)
                        .timeout(Duration.ofSeconds(20))
                        .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                        .build();
                HttpResponse<String> fbResp = httpClient.send(fallbackReq, HttpResponse.BodyHandlers.ofString());
                if (fbResp.statusCode() == 200) {
                    JsonNode root = objectMapper.readTree(fbResp.body());
                    JsonNode textNode = root.path("candidates").path(0).path("content").path("parts").path(0).path("text");
                    if (!textNode.isMissingNode() && !textNode.asText().isBlank()) {
                        return cleanAiResponse(textNode.asText());
                    }
                } else {
                    log.warn("Gemini fallback {} respondió status {}: {}", fallbackModel, fbResp.statusCode(), fbResp.body());
                }
            }
        } catch (Exception e) {
            log.warn("Gemini API call threw exception, falling back to HYBRID_DB: {}", e.getMessage(), e);
        }
        return null;
    }

    private String cleanAiResponse(String raw) {
        if (raw == null) return null;
        return raw.replaceAll("\\*\\*", "")
                .replaceAll("\\*", "")
                .replaceAll("(?m)^#+\\s*", "")
                .replaceAll("[\\p{So}\\p{Cn}]", "")
                .trim();
    }

    private boolean isRecommendationOrComparisonQuery(String text) {
        return containsAny(text,
                "recomienda", "recomiendas", "recomiendame", "recomendar", "recomendacion",
                "la mejor", "el mejor", "lo mejor", "las mejores", "los mejores",
                "dame la mejor", "dame el mejor", "cual elijo", "cual compro", "cual llevo", "cual conviene",
                "porque", "por que", "diferencia", "cual es mejor", "que me aconsejas",
                "cual me sugieres", "cual elegir", "cual es de mejor calidad", "cual dura mas"
        );
    }

    private ChatbotResponse handleContextualRecommendation(
            String sessionId,
            String rawMessage,
            String normalized,
            ChatSessionState session
    ) {
        if (session == null || session.getLastSuggestedParts() == null || session.getLastSuggestedParts().isEmpty()) {
            String promptMsg = "Para brindarte la mejor recomendación y explicarte por qué técnicamente, por favor indícame qué repuesto buscas (por ejemplo: filtro de aceite, aceite de motor o pastillas de freno) y para qué vehículo (marca, modelo y año).";
            return enrichAndBuild(sessionId, rawMessage, promptMsg, "RECOMMENDATION_ADVISORY", null, List.of());
        }

        List<PartResponse> parts = session.getLastSuggestedParts();
        String vehicleDesc = session.getVehicleDesc() != null ? session.getVehicleDesc() : "tu vehículo";

        // Case A: Filter recommendation (if last search had filters)
        PartResponse filter = parts.stream().filter(p -> p.name().toLowerCase().contains("filtro")).findFirst().orElse(null);
        if (filter != null) {
            String reply = String.format(
                "Para tu %s, la mejor recomendación es el %s (S/ %.2f). Cuenta con válvula antirretorno y medio filtrante de microfibra que protege la presión de lubricación y evita el desgaste prematuro del motor.",
                vehicleDesc, filter.name(), filter.salePrice()
            );
            return enrichAndBuild(sessionId, rawMessage, reply, "RECOMMENDATION_ADVISORY", null, List.of(filter));
        }

        // Case B: Oils / Lubricants recommendation
        boolean hasOil = parts.stream().anyMatch(p -> p.name().toLowerCase().contains("aceite") || (p.categoryName() != null && p.categoryName().toLowerCase().contains("lubricante")));
        if (hasOil) {
            PartResponse castrolEdge = parts.stream()
                    .filter(p -> p.name().toLowerCase().contains("5w-30") || p.name().toLowerCase().contains("edge"))
                    .findFirst()
                    .orElse(parts.get(0));
            String reply = String.format(
                "Para tu %s, la mejor opción recomendada es el %s (S/ %.2f). Su fórmula 100%% sintética cumple con la norma API SP requerida para motores VVT-i, garantizando máxima fluidez y protección contra el calor en ciudad.",
                vehicleDesc, castrolEdge.name(), castrolEdge.salePrice()
            );
            return enrichAndBuild(sessionId, rawMessage, reply, "RECOMMENDATION_ADVISORY", null, List.of(castrolEdge));
        }

        // Case C: Brake pads
        boolean hasBrakes = parts.stream().anyMatch(p -> p.name().toLowerCase().contains("pastilla") || (p.categoryName() != null && p.categoryName().toLowerCase().contains("freno")));
        if (hasBrakes) {
            PartResponse brembo = parts.stream().filter(p -> p.manufacturerBrand().toLowerCase().contains("brembo")).findFirst().orElse(null);
            PartResponse best = brembo != null ? brembo : parts.get(0);
            String reply = String.format(
                "Para tu %s, te recomiendo las pastillas %s (S/ %.2f). Ofrecen excelente coeficiente de fricción, disipación de calor y certificación ECE R90 para una frenada firme y silenciosa.",
                vehicleDesc, best.name(), best.salePrice()
            );
            return enrichAndBuild(sessionId, rawMessage, reply, "RECOMMENDATION_ADVISORY", null, List.of(best));
        }

        // Case D: Spark Plugs (NGK Iridium vs standard)
        boolean hasPlugs = parts.stream().anyMatch(p -> p.name().toLowerCase().contains("bujia") || p.name().toLowerCase().contains("bujía"));
        if (hasPlugs) {
            PartResponse iridium = parts.stream().filter(p -> p.name().toLowerCase().contains("iridium")).findFirst().orElse(parts.get(0));
            String reply = String.format(
                "Para tu %s, la mejor opción son las bujías %s (S/ %.2f). Su punta de iridio de 0.6 mm garantiza encendido instantáneo y una vida útil prolongada de hasta 100,000 km.",
                vehicleDesc, iridium.name(), iridium.salePrice()
            );
            return enrichAndBuild(sessionId, rawMessage, reply, "RECOMMENDATION_ADVISORY", null, List.of(iridium));
        }

        // Case E: General parts
        PartResponse bestPart = parts.get(0);
        String reply = String.format(
            "Para tu %s, te recomiendo %s (%s | S/ %.2f) por contar con ajuste milimétrico de equipo original y garantía directa de 12 meses.",
            vehicleDesc, bestPart.name(), bestPart.manufacturerBrand(), bestPart.salePrice()
        );
        return enrichAndBuild(sessionId, rawMessage, reply, "RECOMMENDATION_ADVISORY", null, List.of(bestPart));
    }

    private boolean isAutomotiveTechnicalQuery(String text) {
        return containsAny(text,
                "bujia", "bujias", "chispa", "iridium", "cobre",
                "freno", "frenos", "pastilla", "pastillas", "disco", "discos", "chirrido", "chillido", "frenado",
                "aceite", "lubricante", "viscosidad", "5w-30", "15w-40", "10w-40", "sintetico", "mineral",
                "amortiguador", "amortiguadores", "suspension",
                "refrigerante", "coolant", "calienta", "temperatura",
                "bateria", "alternador", "arrancador",
                "embrague", "clutch", "disco de embrague",
                "filtro de aire", "filtro de aceite", "filtro de gasolina",
                "humo blanco", "humo negro", "humo azul", "pierde fuerza"
        );
    }

    private ChatbotResponse handleAutomotiveTechnicalConsultation(
            String sessionId,
            String rawMessage,
            String normalized,
            ChatSessionState session
    ) {
        StringBuilder sb = new StringBuilder();

        if (containsAny(normalized, "chirrido", "chillido", "ruido al frenar", "chillan")) {
            sb.append("Un chirrido agudo al frenar suele deberse a dos factores mecánicos comunes:\n\n")
              .append("1. **Avisador acústico de pastillas**: La lámina metálica incorporada en la pastilla roza el disco cuando el compuesto de fricción baja de 3 mm de espesor, indicando cambio urgente.\n")
              .append("2. **Cristalización de disco o pastilla**: Producida por frenadas violentas continuas o recalentamiento sin asentamiento adecuado.\n\n")
              .append("En Repuestos Asunción disponemos de pastillas **Brembo** y **Bosch** con láminas aislantes anti-ruido y líquido Bosch DOT 4. ¿Para qué vehículo las necesitas?");
        } else if (containsAny(normalized, "humo blanco", "humo negro", "humo azul")) {
            sb.append("Diagnóstico por color de humo en el tubo de escape:\n\n")
              .append("• **Humo blanco espeso y constante**: Indica paso de refrigerante a la cámara de combustión (empaque de culata soplado o fisura).\n")
              .append("• **Humo negro**: Mezcla rica por exceso de combustible o falta de aire (filtro de aire saturado, inyectores goteando o sensor de oxígeno defectuoso).\n")
              .append("• **Humo azulado**: Consumo de aceite de motor por retenes de válvula desgastados o anillos de pistón pegados.\n\n")
              .append("Si necesitas filtros, bujías o sensores, indícanos tu modelo para consultar piezas compatibles.");
        } else if (containsAny(normalized, "refrigerante", "coolant", "agua")) {
            sb.append("Sobre el sistema de enfriamiento del motor:\n\n")
              .append("Recomendamos utilizar **Refrigerante 50/50 listo para usar (como Prestone)** en lugar de agua común. El agua hierve a 100°C y oxida las galerías internas del motor de aluminio y la bomba de agua. La mezcla 50/50 eleva el punto de ebullición hasta 129°C y contiene inhibidores orgánicos contra la corrosión y cavitación.\n\n")
              .append("Disponemos de Prestone 50/50 oficial a S/ 48.00 el galón.");
        } else if (containsAny(normalized, "bujia", "bujias", "iridium", "cobre")) {
            sb.append("Comparativa técnica de bujías de encendido:\n\n")
              .append("• **NGK Laser Iridium (Recomendada)**: Electrodo de 0.6 mm de iridio y pastilla de platino. Genera chispa más potente con menor consumo y dura hasta **100,000 km**.\n")
              .append("• **Bujías convencionales de Cobre**: Económicas pero con vida útil de 20,000 km.\n\n")
              .append("En Repuestos Asunción contamos con stock de NGK Laser Iridium y Bosch Double Platinum. ¿Qué marca y modelo de auto conduces?");
        } else {
            sb.append("En Repuestos Automotrices Asunción somos especialistas en repuestos certificados OEM y Aftermarket premium (Brembo, Bosch, Castrol, Mobil, Denso, NGK, Mann Filter, KYB, Valeo).\n\n")
              .append("Para darte una asesoría técnica exacta con precios en tiempo real y tolerancias de fábrica, por favor indícanos el **modelo, marca y año** de tu vehículo.");
        }

        return enrichAndBuild(sessionId, rawMessage, sb.toString(), "AUTOMOTIVE_CONSULTATION", null, List.of());
    }

    private boolean matchesStemmedKeywords(Part p, List<String> keywords) {
        StringBuilder primarySb = new StringBuilder();
        primarySb.append(p.getName()).append(' ')
                .append(p.getCategory().getName()).append(' ')
                .append(p.getManufacturerBrand().getName()).append(' ');
        if (p.getSku() != null) {
            primarySb.append(p.getSku()).append(' ');
        }
        if (p.getOemCode() != null && !p.getOemCode().isBlank()) {
            primarySb.append(p.getOemCode()).append(' ');
        }
        for (PartCompatibility c : p.getCompatibilities()) {
            if (c.getEngineSpec() != null) primarySb.append(' ').append(c.getEngineSpec());
        }
        String primaryHaystack = CatalogService.normalizeText(primarySb.toString());

        // 1. Direct match on Part Name, Brand, Category, SKU, OEM or Engine Spec
        boolean primaryMatch = keywords.stream().anyMatch(kw -> {
            String stem = stemSpanish(kw);
            if (kw.startsWith("lubrican") && (primaryHaystack.contains("lubricac") || primaryHaystack.contains("aceite"))) {
                return true;
            }
            if ((kw.equals("aceite") || kw.equals("aceites")) && primaryHaystack.contains("lubricac")) {
                return true;
            }
            return primaryHaystack.contains(kw) || (stem.length() >= 3 && primaryHaystack.contains(stem));
        });
        if (primaryMatch) {
            return true;
        }

        return false;
    }

    private String stemSpanish(String word) {
        if (word.endsWith("es") && word.length() > 5) {
            return word.substring(0, word.length() - 2);
        }
        if (word.endsWith("s") && word.length() > 4) {
            return word.substring(0, word.length() - 1);
        }
        return word;
    }

    private String buildVehicleDescription(VehicleMake make, VehicleModel model, Integer year) {
        List<String> parts = new ArrayList<>();
        if (make != null) parts.add(make.getName());
        if (model != null) parts.add(model.getName());
        if (year != null) parts.add(String.valueOf(year));
        return String.join(" ", parts);
    }

    private boolean containsWord(String text, String word) {
        if (word.isEmpty()) return false;
        Pattern p = Pattern.compile("(^|\\s|[^a-z0-9])" + Pattern.quote(word) + "($|\\s|[^a-z0-9])");
        return p.matcher(text).find();
    }

    private boolean containsAny(String text, String... terms) {
        for (String t : terms) {
            if (text.contains(t)) {
                return true;
            }
        }
        return false;
    }

    private int getVehiclePartPriority(Part p) {
        String name = p.getName().toLowerCase();
        if (name.contains("aceite") && !name.contains("filtro") && !name.contains("caja")) return 1;
        if (name.contains("filtro") && name.contains("aceite")) return 2;
        if (name.contains("filtro") && name.contains("aire") && !name.contains("cabina")) return 3;
        if (name.contains("pastilla") || name.contains("freno")) return 4;
        if (name.contains("bujia") || name.contains("bujía")) return 5;
        if (name.contains("filtro") && name.contains("cabina")) return 6;
        if (name.contains("amortiguador")) return 7;
        if (name.contains("embrague")) return 8;
        return 9;
    }

    private Set<String> buildValidCatalogAndAutomotiveVocabulary(List<Part> activeParts) {
        Set<String> vocab = new HashSet<>(STOP_WORDS);
        for (Part p : activeParts) {
            StringBuilder sb = new StringBuilder();
            if (p.getName() != null) sb.append(p.getName()).append(' ');
            if (p.getCategory() != null && p.getCategory().getName() != null) sb.append(p.getCategory().getName()).append(' ');
            if (p.getManufacturerBrand() != null && p.getManufacturerBrand().getName() != null) sb.append(p.getManufacturerBrand().getName()).append(' ');
            if (p.getSku() != null) sb.append(p.getSku()).append(' ');
            if (p.getOemCode() != null) sb.append(p.getOemCode()).append(' ');
            for (PartCompatibility c : p.getCompatibilities()) {
                if (c.getEngineSpec() != null) sb.append(c.getEngineSpec()).append(' ');
            }
            String norm = CatalogService.normalizeText(sb.toString());
            for (String token : norm.replaceAll("[^a-z0-9-]", " ").split("\\s+")) {
                if (token.length() >= 2) {
                    vocab.add(token);
                    vocab.add(stemSpanish(token));
                }
            }
        }
        vocab.addAll(Set.of(
                "pastilla", "pastillas", "freno", "frenos", "disco", "discos", "tambor", "zapata", "zapatas",
                "bloque", "bloques", "filtro", "filtros", "aceite", "aceites", "lubricante", "lubricantes",
                "aire", "cabina", "antipolen", "combustible", "petroleo", "gasolina", "diesel", "petrolero",
                "gasolinero", "amortiguador", "amortiguadores", "suspension", "trapecio", "rotula", "terminal",
                "terminales", "axial", "bieleta", "barra", "rodaje", "rodamiento", "cubo", "embrague", "collarin",
                "plato", "volante", "caja", "transmision", "diferencial", "corona", "bujia", "bujias", "iridium",
                "platino", "cobre", "bobina", "bobinas", "encendido", "ignicion", "bateria", "baterias",
                "alternador", "arrancador", "foco", "focos", "halogeno", "halogenos", "led", "fusible", "fusibles",
                "sensor", "sensores", "oxigeno", "maf", "map", "ckp", "cmp", "abs", "correa", "correas", "faja",
                "fajas", "distribucion", "accesorios", "tensor", "polea", "bomba", "agua", "radiador", "termostato",
                "refrigerante", "coolant", "anticongelante", "manguera", "empaque", "empaquetadura", "culata",
                "reten", "valvula", "valvulas", "inyector", "inyectores", "carburador", "plumilla", "plumillas",
                "limpiaparabrisas", "parabrisas", "espejo", "faro", "faros", "neblinero", "parachoque",
                "ambientador", "ambientadores", "pinito", "franela", "franelas", "microfibra", "pano", "panos",
                "silicona", "shampoo", "champu", "cera", "limpiador", "desengrasante", "aflojatodo", "pasacorriente",
                "cable", "cables", "delantero", "delantera", "delanteros", "delanteras", "trasero", "trasera",
                "traseros", "traseras", "posterior", "posteriores", "izquierdo", "izquierda", "derecho", "derecha",
                "original", "originales", "alternativo", "alternativos", "aftermarket", "sintetico", "semisintetico",
                "mineral", "galon", "litro", "litros", "5w30", "5w-30", "10w40", "10w-40", "15w40", "15w-40",
                "20w50", "20w-50", "75w90", "75w-90", "80w90", "80w-90", "atf", "dot4", "dot", "juego", "par",
                "kit", "unidad", "unidades", "barato", "barata", "caro", "cara", "economico", "economica",
                "mejor", "mejores", "bueno", "buena", "calidad", "garantia", "bosch", "brembo", "denso", "mann",
                "kyb", "gates", "aisin", "ngk", "castrol", "mobil", "prestone", "valeo", "monroe", "bando",
                "sonax", "wd40", "wd-40", "stp", "narva", "delvac", "edge", "helix", "magnatec", "ceramica",
                "ceramicas", "ventilado", "ventilados", "blindado", "multivia", "pesada", "flota", "camioneta",
                "sedan", "hatchback", "suv", "pickup", "pick-up", "turbo", "common", "rail", "vvti", "vvt-i",
                "santa", "anita", "lima", "ate", "molina", "agustino", "delivery", "envio", "recojo", "mostrador"
        ));
        return vocab;
    }

    private boolean isKnownCatalogOrAutomotiveTerm(String token, Set<String> validVocabulary) {
        if (token == null || token.isBlank()) return true;
        if (token.matches("^\\d+$")) return true;
        if (validVocabulary.contains(token)) return true;
        String stemmed = stemSpanish(token);
        return validVocabulary.contains(stemmed);
    }
    public java.util.Map<String, Object> getDiagnostics() {
        java.util.Map<String, Object> diag = new java.util.LinkedHashMap<>();
        diag.put("geminiKeyConfigured", !geminiApiKey.isEmpty());
        diag.put("geminiKeyMasked", geminiApiKey.isEmpty() ? "NOT_CONFIGURED" : (geminiApiKey.substring(0, Math.min(8, geminiApiKey.length())) + "..." + geminiApiKey.substring(Math.max(0, geminiApiKey.length() - 4))));
        diag.put("geminiModel", geminiModel);
        if (!geminiApiKey.isEmpty()) {
            try {
                URI uri = URI.create("https://generativelanguage.googleapis.com/v1beta/models/" + geminiModel + ":generateContent?key=" + geminiApiKey);
                String testJson = "{\"contents\":[{\"parts\":[{\"text\":\"Test ping\"}]}]}";
                HttpRequest req = HttpRequest.newBuilder(uri)
                        .header("Content-Type", "application/json")
                        .header("x-goog-api-key", geminiApiKey)
                        .timeout(Duration.ofSeconds(10))
                        .POST(HttpRequest.BodyPublishers.ofString(testJson))
                        .build();
                HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
                diag.put("testHttpStatus", resp.statusCode());
                if (resp.statusCode() == 200) {
                    JsonNode root = objectMapper.readTree(resp.body());
                    String text = root.path("candidates").path(0).path("content").path("parts").path(0).path("text").asText();
                    diag.put("testResponse", text.trim());
                    diag.put("connectionSuccessful", true);
                } else {
                    diag.put("testErrorBody", resp.body());
                    diag.put("connectionSuccessful", false);
                }
            } catch (Exception e) {
                diag.put("testException", e.getClass().getSimpleName() + ": " + e.getMessage());
                diag.put("connectionSuccessful", false);
            }
        } else {
            diag.put("connectionSuccessful", false);
            diag.put("reason", "Variable GEMINI_API_KEY no presente en entorno");
        }
        return diag;
    }
}