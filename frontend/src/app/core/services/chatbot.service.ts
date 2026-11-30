import { HttpClient } from '@angular/common/http';
import { inject, Injectable } from '@angular/core';
import { Observable, of } from 'rxjs';
import { ChatbotRequest, ChatbotResponse } from '../models/api.models';
import { ApiConfigService } from './api-config.service';

const SESSION_KEY = 'asuncion_chatbot_session_id';

const CATALOG_MODELS_BY_MAKE: Record<string, string[]> = {
  toyota: ['hilux', 'yaris', 'corolla', 'probox', 'caldina', 'rav4', 'fortuner', 'hiace', 'avanza', 'etios', 'rush', 'prado', 'land cruiser'],
  nissan: ['frontier', 'sentra', 'tiida', 'versa', 'navara', 'sunny', 'ad', 'march', 'kicks', 'x-trail', 'xtrail', 'qashqai', 'urvan', 'patrol'],
  hyundai: ['accent', 'elantra', 'h-100', 'h100', 'tucson', 'santa fe', 'santafe', 'creta', 'i10', 'grand i10', 'i20', 'i30', 'sonata', 'h-1', 'h1', 'porter', 'county', 'hd65', 'hd78', 'veloster', 'atos', 'getz'],
  kia: ['rio', 'picanto', 'cerato', 'sportage', 'sorento', 'soluto', 'seltos', 'soul', 'carens', 'carnival', 'k2700', 'frontier'],
  mitsubishi: ['l200', 'montero', 'asx', 'outlander', 'lancer', 'mirage', 'xpander', 'canter', 'fuso', 'rosa'],
  isuzu: ['npr', 'forward', 'd-max', 'dmax', 'nkr', 'nlr', 'nqr', 'frr', 'fvr'],
  hino: ['dutro', '300', '500', '700', 'fc', 'gd', 'gh', 'fm'],
  volvo: ['fh', 'fm', 'fmx', 'vm', 'xc60', 'xc90', 'xc40', 's60', 'b9r', 'b11r'],
  scania: ['serie r', 'r450', 'r410', 'r500', 'g410', 'p360', 'k410', 'serie p', 'serie g'],
};

const DISPLAY_MODELS_BY_MAKE: Record<string, string> = {
  toyota: 'Toyota Hilux, Yaris, Corolla y Probox',
  nissan: 'Nissan Frontier, Sentra, Tiida y Versa',
  hyundai: 'Hyundai Accent, Elantra y H-100',
  kia: 'Kia Rio, Picanto y Cerato',
  mitsubishi: 'Mitsubishi L200',
  isuzu: 'Isuzu NPR y Forward',
  hino: 'Hino Dutro Serie 300/500',
  volvo: 'Volvo FH Heavy Duty',
  scania: 'Scania Serie R',
};

const EXTERNAL_KNOWN_MAKES: Record<string, string[]> = {
  honda: ['civic', 'cr-v', 'crv', 'fit', 'accord', 'pilot', 'hr-v', 'hrv', 'wr-v', 'city', 'odyssey'],
  suzuki: ['swift', 'alto', 'celerio', 'vitara', 'grand vitara', 'nomade', 'ertiga', 'baleno', 'dzire', 'jimny', 'apv', 'carry', 'spresso', 's-presso'],
  chevrolet: ['spark', 'sail', 'aveo', 'cruze', 'onix', 'tracker', 'captiva', 'spin', 'n300', 'n400', 'Colorado', 'd-max', 'dmax', 'silverado', 'tahoe', 'optima'],
  mazda: ['mazda 2', 'mazda2', 'mazda 3', 'mazda3', 'mazda 6', 'cx-3', 'cx3', 'cx-5', 'cx5', 'cx-30', 'cx30', 'cx-9', 'bt-50', 'bt50'],
  ford: ['ranger', 'ecosport', 'escape', 'explorer', 'f-150', 'f150', 'fiesta', 'focus', 'territory', 'edge', 'mustang', 'transit'],
  volkswagen: ['gol', 'voyage', 'polo', 'virtus', 'jetta', 'golf', 'tiguan', 'taos', 't-cross', 'tcross', 'amarok', 'saveiro', 'bora', 'escarabajo'],
  renault: ['duster', 'logan', 'sandero', 'stepway', 'kwid', 'koleos', 'oroch', 'kangoo', 'master', 'clio'],
  peugeot: ['206', '207', '208', '301', '308', '2008', '3008', '5008', 'partner', 'boxer', 'expert'],
  subaru: ['impreza', 'xv', 'crosstrek', 'forester', 'outback', 'wrx', 'legacy'],
  chery: ['tiggo', 'qq', 'arrizo', 'fulwin'],
  jac: ['s2', 's3', 'js2', 'js3', 'js4', 't6', 't8', 'refine', 'sunray'],
  changan: ['cs15', 'cs35', 'cs55', 'alsvin', 'hunter', 'honor'],
  dfsk: ['glory', '500', '560', '580', 'k07', 'c37'],
  haval: ['h6', 'jolion', 'h2', 'dargo'],
  geely: ['coolray', 'gx3', 'azkarra', 'okavango', 'emgrand'],
  daewoo: ['tico', 'matiz', 'cielo', 'lanos', 'nubira'],
  tesla: ['model 3', 'model y', 'model s', 'model x', 'cybertruck'],
  byd: ['yuan', 'song', 'han', 'tang', 'dolphin', 'seal', 'f3'],
  bmw: ['serie 1', 'serie 3', 'serie 5', 'x1', 'x3', 'x5', '320i', '318i'],
  audi: ['a1', 'a3', 'a4', 'a6', 'q2', 'q3', 'q5', 'q7'],
  mercedes: ['clase a', 'clase c', 'clase e', 'gla', 'glc', 'gle', 'sprinter', 'actros', 'atego'],
  jeep: ['compass', 'renegade', 'cherokee', 'grand cherokee', 'wrangler'],
};

const VALID_AUTOMOTIVE_WORDS = new Set([
  'hola', 'buenas', 'buenos', 'dias', 'tardes', 'noches', 'saludos', 'por', 'favor',
  'dame', 'dar', 'tienen', 'tiene', 'hay', 'busco', 'necesito', 'quiero', 'quisiera',
  'venden', 'vende', 'recomienda', 'recomiendas', 'recomiendame', 'cual', 'que', 'como',
  'para', 'con', 'sin', 'del', 'las', 'los', 'una', 'uno', 'unos', 'unas', 'mi', 'mis',
  'el', 'la', 'de', 'en', 'un', 'es', 'son', 'me', 'te', 'se', 'le', 'les', 'este', 'esta',
  'auto', 'carro', 'vehiculo', 'camioneta', 'camion', 'motor', 'modelo', 'marca', 'ano', 'año',
  'repuesto', 'repuestos', 'pieza', 'piezas', 'producto', 'productos', 'articulo', 'articulos',
  'precio', 'precios', 'stock', 'disponible', 'disponibles', 'compatible', 'compatibles',
  'filtro', 'filtros', 'aceite', 'aceites', 'lubricante', 'lubricantes', 'aire', 'cabina',
  'antipolen', 'combustible', 'petroleo', 'gasolina', 'diesel', 'petrolero', 'gasolinero',
  'pastilla', 'pastillas', 'freno', 'frenos', 'disco', 'discos', 'tambor', 'zapata', 'zapatas',
  'bloque', 'bloques', 'liquido', 'dot', 'dot4', 'amortiguador', 'amortiguadores', 'suspension',
  'trapecio', 'rotula', 'rotulas', 'terminal', 'terminales', 'axial', 'bieleta', 'barra',
  'rodaje', 'rodamiento', 'cubo', 'embrague', 'collarin', 'plato', 'volante', 'caja',
  'transmision', 'diferencial', 'corona', 'bujia', 'bujias', 'iridium', 'platino', 'cobre',
  'bobina', 'bobinas', 'encendido', 'ignicion', 'bateria', 'baterias', 'alternador',
  'arrancador', 'foco', 'focos', 'halogeno', 'halogenos', 'led', 'h4', 'h7', 'fusible',
  'fusibles', 'sensor', 'sensores', 'oxigeno', 'maf', 'map', 'ckp', 'cmp', 'abs', 'correa',
  'correas', 'faja', 'fajas', 'distribucion', 'accesorios', 'tensor', 'polea', 'bomba',
  'agua', 'radiador', 'termostato', 'refrigerante', 'coolant', 'anticongelante', 'manguera',
  'empaque', 'empaquetadura', 'culata', 'reten', 'valvula', 'valvulas', 'inyector', 'inyectores',
  'carburador', 'plumilla', 'plumillas', 'limpiaparabrisas', 'parabrisas', 'espejo', 'faro',
  'faros', 'neblinero', 'parachoque', 'ambientador', 'ambientadores', 'pinito', 'franela',
  'franelas', 'microfibra', 'pano', 'panos', 'silicona', 'shampoo', 'champu', 'cera',
  'limpiador', 'desengrasante', 'aflojatodo', 'pasacorriente', 'cable', 'cables',
  'delantero', 'delantera', 'delanteros', 'delanteras', 'trasero', 'trasera', 'traseros',
  'traseras', 'posterior', 'posteriores', 'izquierdo', 'izquierda', 'derecho', 'derecha',
  'original', 'originales', 'alternativo', 'alternativos', 'aftermarket', 'oem', 'sku',
  'sintetico', 'semisintetico', 'mineral', 'galon', 'litro', 'litros', '5w30', '5w-30',
  '10w40', '10w-40', '15w40', '15w-40', '20w50', '20w-50', '75w90', '75w-90', '80w90',
  '80w-90', 'atf', 'juego', 'par', 'kit', 'unidad', 'unidades', 'barato', 'barata', 'caro',
  'cara', 'economico', 'economica', 'mejor', 'mejores', 'bueno', 'buena', 'calidad', 'garantia',
  'bosch', 'brembo', 'denso', 'mann', 'kyb', 'gates', 'aisin', 'ngk', 'castrol', 'mobil',
  'prestone', 'valeo', 'monroe', 'bando', '555', 'sonax', 'wd40', 'wd-40', 'stp', '3m',
  'narva', 'delvac', 'edge', 'helix', 'magnatec', 'ceramica', 'ceramicas', 'ventilado',
  'ventilados', 'blindado', 'multivia', 'pesada', 'flota', 'sedan', 'hatchback', 'suv',
  'pickup', 'pick-up', 'turbo', 'common', 'rail', 'vvti', 'vvt-i', 'santa', 'anita', 'lima',
  'ate', 'molina', 'agustino', 'delivery', 'envio', 'recojo', 'mostrador', 'tienda', 'almacen',
  'cobertura', 'tarifa', 'tarifas', 'pin', 'dni', 'reniec', 'ruc', 'sunat', 'factura', 'boleta',
  'combo', 'combos', 'mayorista', 'horario', 'direccion', 'telefono', 'pago', 'culqi', 'yape', 'plin',
  'hace', 'hacen', 'sirve', 'sirven', 'queda', 'quedan', 'calza', 'leva', 'lleva', 'usa', 'poner',
  'cambiar', 'cambio', 'chirrido', 'chillido', 'ruido', 'humo', 'blanco', 'negro', 'azul', 'calienta',
]);

@Injectable({ providedIn: 'root' })
export class ChatbotService {
  private readonly http = inject(HttpClient);
  private readonly apiConfig = inject(ApiConfigService);

  readonly sessionId = this.getOrCreateSessionId();

  sendMessage(message: string): Observable<ChatbotResponse> {
    const cleanMsg = message.trim();
    const localTrap = this.detectClientSideVehicleTrap(cleanMsg);
    if (localTrap) {
      return of(localTrap);
    }

    const payload: ChatbotRequest = {
      message: cleanMsg,
      sessionId: this.sessionId,
    };
    return this.http.post<ChatbotResponse>(`${this.apiConfig.apiUrl}/chatbot/message`, payload);
  }

  private detectClientSideVehicleTrap(rawMessage: string): ChatbotResponse | null {
    const norm = rawMessage
      .toLowerCase()
      .normalize('NFD')
      .replace(/[\u0300-\u036f]/g, '')
      .trim();

    // Verify if the query is asking for a spare part for a vehicle ("para ...")
    const allCatalogMakes = Object.keys(CATALOG_MODELS_BY_MAKE);
    const allExternalMakes = Object.keys(EXTERNAL_KNOWN_MAKES);

    let detectedCatalogMake: string | null = null;
    for (const mk of allCatalogMakes) {
      if (new RegExp(`(^|\\s|[^a-z0-9])${mk}($|\\s|[^a-z0-9])`).test(norm)) {
        detectedCatalogMake = mk;
        break;
      }
    }

    let detectedExternalMake: string | null = null;
    for (const mk of allExternalMakes) {
      if (new RegExp(`(^|\\s|[^a-z0-9])${mk}($|\\s|[^a-z0-9])`).test(norm)) {
        detectedExternalMake = mk;
        break;
      }
    }

    // Check if any known model (catalog or external) is present
    let detectedKnownModel: { model: string; make: string } | null = null;
    for (const [mk, models] of Object.entries(CATALOG_MODELS_BY_MAKE)) {
      for (const md of models) {
        if (new RegExp(`(^|\\s|[^a-z0-9])${md.replace('-', '[-\\s]?')}($|\\s|[^a-z0-9])`).test(norm)) {
          detectedKnownModel = { model: md, make: mk };
          break;
        }
      }
      if (detectedKnownModel) break;
    }
    if (!detectedKnownModel) {
      for (const [mk, models] of Object.entries(EXTERNAL_KNOWN_MAKES)) {
        for (const md of models) {
          if (new RegExp(`(^|\\s|[^a-z0-9])${md.replace('-', '[-\\s]?')}($|\\s|[^a-z0-9])`).test(norm)) {
            detectedKnownModel = { model: md, make: mk };
            break;
          }
        }
        if (detectedKnownModel) break;
      }
    }

    // Case 1: User mentioned a known Make (e.g. "Hyundai" or "Toyota"), no valid model was matched,
    // and there is an unrecognized word after the make or in the query (e.g., "hyundai fenec")
    const activeMake = detectedCatalogMake || detectedExternalMake;
    if (activeMake && !detectedKnownModel) {
      const tokens = norm.replace(/[^a-z0-9-]/g, ' ').split(/\s+/).filter((t) => t.length >= 3);
      const unknownTokens = tokens.filter(
        (t) =>
          t !== activeMake &&
          !/^\d+$/.test(t) &&
          !VALID_AUTOMOTIVE_WORDS.has(t) &&
          !VALID_AUTOMOTIVE_WORDS.has(t.replace(/es$/, '')) &&
          !VALID_AUTOMOTIVE_WORDS.has(t.replace(/s$/, ''))
      );

      if (unknownTokens.length > 0) {
        const makeCap = activeMake.charAt(0).toUpperCase() + activeMake.slice(1);
        const fakeModelCap = unknownTokens
          .map((t) => t.charAt(0).toUpperCase() + t.slice(1))
          .join(' ');
        const realModels =
          DISPLAY_MODELS_BY_MAKE[activeMake] ||
          (EXTERNAL_KNOWN_MAKES[activeMake] || []).slice(0, 4).map((m) => m.toUpperCase()).join(', ');
        return {
          reply: `Aclaración técnica automotriz: El modelo "${makeCap} ${fakeModelCap}" no existe en el mercado automotor ni se encuentra registrado en nuestro catálogo técnico. Para la marca ${makeCap}, en Autopartes Asunción contamos únicamente con repuestos compatibles para modelos reales (${realModels}). Por favor, verifica el modelo exacto de tu vehículo antes de comprar.`,
          intent: 'NON_EXISTENT_VEHICLE_TRAP',
          engineUsed: 'HYBRID_DB',
          trackedOrder: null,
          suggestedParts: [],
          quickReplies: [
            '¿Tienen pastillas de freno para Toyota Hilux 2020?',
            '¿Tienen filtros de aceite para Hyundai Accent?',
            '¿Cuál es su radio de cobertura y costo de delivery?',
          ],
        };
      }
    }

    // Case 2: No known make AND no known model, but user asked "para [algo]" where [algo] has unknown vehicle words (e.g. "filtro de aceite para fenec")
    if (!activeMake && !detectedKnownModel && /\bpara\s+([a-z0-9\s-]{3,})$/.test(norm)) {
      const afterPara = (norm.match(/\bpara\s+([a-z0-9\s-]{3,})$/)?.[1] || '').trim();
      const afterTokens = afterPara.split(/\s+/).filter((t) => t.length >= 3 && !/^\d+$/.test(t));
      const unknownVehicleWords = afterTokens.filter(
        (t) =>
          !VALID_AUTOMOTIVE_WORDS.has(t) &&
          !VALID_AUTOMOTIVE_WORDS.has(t.replace(/es$/, '')) &&
          !VALID_AUTOMOTIVE_WORDS.has(t.replace(/s$/, ''))
      );
      if (unknownVehicleWords.length > 0) {
        const fakeBrandCap = unknownVehicleWords
          .map((t) => t.charAt(0).toUpperCase() + t.slice(1))
          .join(' ');
        return {
          reply: `Aclaración técnica automotriz: La marca o modelo de vehículo "${fakeBrandCap}" no existe en el parque automotor ni figura en nuestro catálogo técnico. En Autopartes Asunción comercializamos repuestos certificados para vehículos reales de las marcas Toyota, Nissan, Hyundai, Kia, Mitsubishi, Isuzu, Hino, Volvo y Scania. Por favor, indícame una marca y modelo válido para recomendarte la pieza exacta.`,
          intent: 'NON_EXISTENT_VEHICLE_TRAP',
          engineUsed: 'HYBRID_DB',
          trackedOrder: null,
          suggestedParts: [],
          quickReplies: [
            '¿Tienen pastillas de freno para Toyota Hilux 2020?',
            '¿Tienen filtros de aceite para Hyundai Accent?',
            '¿Cuál es su radio de cobertura y costo de delivery?',
          ],
        };
      }
    }

    return null;
  }

  private getOrCreateSessionId(): string {
    if (typeof window === 'undefined') return 'server-session';
    let existing = sessionStorage.getItem(SESSION_KEY);
    if (!existing) {
      existing = `asu-${Date.now()}-${Math.random().toString(36).slice(2, 9)}`;
      sessionStorage.setItem(SESSION_KEY, existing);
    }
    return existing;
  }
}
