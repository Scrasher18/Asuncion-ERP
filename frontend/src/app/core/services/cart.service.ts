import { computed, effect, inject, Injectable, signal, untracked } from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { Observable, of, Subscription } from 'rxjs';
import { catchError, tap } from 'rxjs/operators';
import { CartItem, CustomComboPair, Part, ReservationSyncResponse } from '../models/api.models';
import { ApiConfigService } from './api-config.service';
import { ToastService } from './toast.service';
import { AuthService } from './auth.service';
import { PromotionService } from './promotion.service';
import { SyncBusService } from './sync-bus.service';

const GUEST_CART_KEY = 'asuncion_cart_guest_v2';
const RESERVATION_SESSION_KEY = 'asuncion_reservation_session_id';
const CUSTOM_COMBOS_KEY = 'asuncion_custom_combos_v1';
const SELECTED_COMBOS_KEY = 'asuncion_selected_combos_v1';
export const POS_ACTIVE_HOLDS_KEY = 'asuncion_pos_active_holds';
export const ONLINE_ACTIVE_HOLDS_KEY = 'asuncion_online_active_holds';

export interface StockAdjustmentItem {
  partId: number;
  partName: string;
  partSku: string;
  previousQuantity: number;
  newQuantity: number;
  reason: string;
  isFullyDepleted: boolean;
}

export interface StockAdjustmentAlert {
  title: string;
  subtitle: string;
  items: StockAdjustmentItem[];
  timestamp: number;
}

@Injectable({ providedIn: 'root' })
export class CartService {
  private readonly http = inject(HttpClient);
  private readonly apiConfig = inject(ApiConfigService);
  private readonly toast = inject(ToastService);
  private readonly authService = inject(AuthService);
  readonly promotionService = inject(PromotionService);
  private readonly syncBus = inject(SyncBusService);

  readonly items = signal<CartItem[]>([]);
  readonly isDrawerOpen = signal<boolean>(false);
  readonly activeStockAlert = signal<StockAdjustmentAlert | null>(null);

  // Stock Reservation (Estado RESERVADO) Signals
  readonly reservationSessionId: string = this.initOrLoadSessionId();
  readonly reservationExpiresAt = signal<number | null>(this.loadStoredExpiresAt());
  readonly reservationRemainingSeconds = signal<number>(this.calculateInitialRemainingSeconds());
  readonly reservedByOthersMap = signal<Record<number, number>>({});
  readonly posActiveHolds = signal<Record<number, number>>(this.loadPosActiveHolds());
  readonly isSyncingReservation = signal<boolean>(false);
  readonly customCombos = signal<CustomComboPair[]>(this.loadCustomCombos());
  readonly selectedComboMainSkus = signal<string[]>(this.loadSelectedCombos());
  private lastProcessedUserId: number | null | undefined = undefined;
  private syncSub?: Subscription;
  private syncRequestId = 0;
  private readonly lastGrantedQuantities = new Map<number, number>();

  readonly hasActiveReservation = computed(() =>
    this.items().length > 0 && this.reservationRemainingSeconds() > 0
  );

  readonly reservationFormattedTimer = computed(() => {
    const secs = Math.max(0, this.reservationRemainingSeconds());
    const mins = Math.floor(secs / 60);
    const rem = secs % 60;
    return `${mins.toString().padStart(2, '0')}:${rem.toString().padStart(2, '0')}`;
  });

  constructor() {
    // Automatically switch and seamlessly migrate cart storage when user logs in, logs out, or registers.
    // All internal signal reads/writes run inside untracked() so this effect only reacts to currentUser changes.
    effect(() => {
      const user = this.authService.currentUser();
      const currentUserId = user?.id ?? null;

      untracked(() => {
        if (this.lastProcessedUserId === currentUserId) {
          return;
        }
        const prevUserId = this.lastProcessedUserId;
        this.lastProcessedUserId = currentUserId;

        let loaded: CartItem[] = [];

        if (currentUserId !== null) {
          const userKey = `asuncion_cart_user_${currentUserId}_v2`;
          const userSaved = this.loadCartFromKey(userKey);
          const guestSaved = this.loadCartFromKey(GUEST_CART_KEY);
          const memoryUnauthed = prevUserId === null ? this.items() : [];
          const unauthedItems = guestSaved.length > 0 ? guestSaved : memoryUnauthed;

          if (unauthedItems.length > 0) {
            const map = new Map<number, CartItem>();
            for (const it of userSaved) {
              map.set(it.part.id, { ...it });
            }
            for (const it of unauthedItems) {
              if (map.has(it.part.id)) {
                const existing = map.get(it.part.id)!;
                const maxStock = existing.part.stockQuantity || it.part.stockQuantity || 999;
                existing.quantity = Math.min(maxStock, existing.quantity + it.quantity);
              } else {
                map.set(it.part.id, { ...it });
              }
            }
            loaded = Array.from(map.values());
            if (typeof window !== 'undefined') {
              localStorage.setItem(userKey, JSON.stringify(loaded));
              localStorage.removeItem(GUEST_CART_KEY);
            }
          } else {
            loaded = userSaved;
          }
        } else {
          // Guest user without active session
          loaded = this.loadCartFromKey(GUEST_CART_KEY);
        }

        this.items.set(loaded);
        if (loaded.length > 0) {
          this.publishOnlineHolds(loaded);
          this.syncReservationWithServer(false);
        } else {
          this.setReservationExpiresAt(null);
          this.reservationRemainingSeconds.set(0);
          this.reservedByOthersMap.set({});
        }
      });
    });

    if (typeof window !== 'undefined') {
      // Real-time synchronization across POS, Catalog, and Multi-Tabs
      this.syncBus.events$.subscribe(() => {
        this.refreshPosHoldsAndReconcile(false);
      });

      // Listen for POS holds or cross-tab changes in real time
      window.addEventListener('storage', (evt) => {
        if (evt.key === POS_ACTIVE_HOLDS_KEY) {
          this.refreshPosHoldsAndReconcile();
        }
      });

      window.addEventListener('asuncion-pos-holds-updated', () => {
        this.refreshPosHoldsAndReconcile();
      });

      setInterval(() => {
        this.refreshPosHoldsAndReconcile(false);
        const exp = this.reservationExpiresAt();
        if (!exp || this.items().length === 0) {
          if (this.reservationRemainingSeconds() !== 0) {
            this.reservationRemainingSeconds.set(0);
          }
          return;
        }
        const diff = Math.max(0, Math.floor((exp - Date.now()) / 1000));
        this.reservationRemainingSeconds.set(diff);
      }, 1000);
    }
  }

  private loadStoredExpiresAt(): number | null {
    if (typeof window === 'undefined') return null;
    const raw = localStorage.getItem('asuncion_cart_expires_at');
    if (!raw) return null;
    const val = Number(raw);
    if (!val || isNaN(val) || val <= Date.now()) {
      localStorage.removeItem('asuncion_cart_expires_at');
      return null;
    }
    return val;
  }

  private calculateInitialRemainingSeconds(): number {
    const exp = this.loadStoredExpiresAt();
    if (!exp) return 0;
    return Math.max(0, Math.floor((exp - Date.now()) / 1000));
  }

  setReservationExpiresAt(timestamp: number | null): void {
    this.reservationExpiresAt.set(timestamp);
    if (typeof window === 'undefined') return;
    if (timestamp && timestamp > Date.now()) {
      localStorage.setItem('asuncion_cart_expires_at', String(timestamp));
    } else {
      localStorage.removeItem('asuncion_cart_expires_at');
    }
  }

  private loadPosActiveHolds(): Record<number, number> {
    if (typeof window === 'undefined') return {};
    try {
      const raw = localStorage.getItem(POS_ACTIVE_HOLDS_KEY);
      if (!raw) return {};
      const parsed = JSON.parse(raw);
      if (parsed && typeof parsed === 'object') {
        if (parsed.expiresAt && typeof parsed.expiresAt === 'number' && parsed.expiresAt < Date.now()) {
          localStorage.removeItem(POS_ACTIVE_HOLDS_KEY);
          return {};
        }
        return parsed.holds || parsed;
      }
      return {};
    } catch {
      return {};
    }
  }

  private publishOnlineHolds(cartItems: CartItem[]): void {
    if (typeof window === 'undefined') return;
    try {
      if (!cartItems || cartItems.length === 0) {
        localStorage.removeItem(ONLINE_ACTIVE_HOLDS_KEY);
      } else {
        const holds: Record<number, number> = {};
        for (const item of cartItems) {
          holds[item.part.id] = (holds[item.part.id] ?? 0) + item.quantity;
        }
        localStorage.setItem(
          ONLINE_ACTIVE_HOLDS_KEY,
          JSON.stringify({
            sessionId: this.reservationSessionId,
            expiresAt: Date.now() + 600_000,
            holds,
          })
        );
      }
      window.dispatchEvent(new CustomEvent('asuncion-online-holds-updated'));
    } catch {
      // ignore storage errors
    }
  }

  dismissStockAlert(): void {
    this.activeStockAlert.set(null);
  }

  refreshPosHoldsAndReconcile(showToast = true): void {
    const latestPos = this.loadPosActiveHolds();
    this.posActiveHolds.set(latestPos);

    const current = this.items();
    if (current.length === 0) return;

    let adjusted = false;
    const nextList: CartItem[] = [];
    const adjustments: StockAdjustmentItem[] = [];

    for (const item of current) {
      const posQty = latestPos[item.part.id] ?? 0;
      const serverOthers = this.reservedByOthersMap()[item.part.id] ?? 0;
      const reservedByOthers = Math.max(posQty, serverOthers);
      const maxAvail = Math.max(0, item.part.stockQuantity - reservedByOthers);
      if (item.quantity > maxAvail) {
        adjusted = true;
        const diff = item.quantity - maxAvail;
        adjustments.push({
          partId: item.part.id,
          partName: item.part.name,
          partSku: item.part.sku,
          previousQuantity: item.quantity,
          newQuantity: maxAvail,
          isFullyDepleted: maxAvail === 0,
          reason: maxAvail === 0
            ? 'Las unidades fueron adquiridas en caja de nuestra tienda física.'
            : `Se redujo en ${diff} und. por atención presencial en mostrador. Tienes ${maxAvail} und. reservadas.`,
        });
        if (showToast) {
          this.toast.warning(
            'Stock reservado en mostrador',
            maxAvail > 0
              ? `Solo quedan ${maxAvail} und. disponibles de ${item.part.name} (el resto está reservado en Caja).`
              : `Las unidades de ${item.part.name} acaban de ser adquiridas en mostrador de tienda física.`
          );
        }
        if (maxAvail > 0) {
          nextList.push({ ...item, quantity: maxAvail });
        }
      } else {
        nextList.push(item);
      }
    }

    if (adjusted) {
      this.items.set(nextList);
      this.persist();
      if (adjustments.length > 0) {
        this.activeStockAlert.set({
          title: 'Stock adquirido en Tienda Física',
          subtitle: 'Un cliente en mostrador completó una compra presencial con prioridad de despacho.',
          items: adjustments,
          timestamp: Date.now(),
        });
      }
      this.syncReservationWithServer(false);
    }
  }

  private initOrLoadSessionId(): string {
    if (typeof window === 'undefined') return 'ssr-session';
    let existing = localStorage.getItem(RESERVATION_SESSION_KEY);
    if (!existing) {
      existing = 'rsv-' + Date.now().toString(36) + '-' + Math.random().toString(36).substring(2, 9);
      localStorage.setItem(RESERVATION_SESSION_KEY, existing);
    }
    return existing;
  }

  readonly totalItems = computed(() =>
    this.items().reduce((acc, item) => acc + item.quantity, 0)
  );

  readonly subtotal = computed(() =>
    this.items().reduce((acc, item) => acc + this.getLineSubtotal(item), 0)
  );

  // Prices in Peru retail/B2B: calculate net & IGV (18%) breakdown cleanly
  readonly netBaseAmount = computed(() => Number((this.subtotal() / 1.18).toFixed(2)));
  readonly igvAmount = computed(() => Number((this.subtotal() - this.netBaseAmount()).toFixed(2)));

  /**
   * Precio unitario sin combo (precio regular, oferta directa individual o tarifa mayorista 4+).
   */
  getNonComboUnitPrice(item: CartItem): number {
    const itemSku = (item.part.sku || '').trim().toUpperCase();
    let price = item.part.salePrice;
    const directPromo = this.promotionService.getDirectOffer(itemSku);
    if (directPromo && directPromo.active) {
      price = Math.min(price, directPromo.promoPrice);
    }
    if (
      item.part.wholesalePrice &&
      item.part.wholesalePrice > 0 &&
      item.quantity >= 4
    ) {
      price = Math.min(price, item.part.wholesalePrice);
    }
    return price;
  }

  /**
   * Evalúa cuántos sets completos de combo (de 2, 3 o más artículos) cubre este ítem en el carrito.
   * Si el combo es de 3 artículos y falta aunque sea 1 en el carrito, activeSets = 0 y nadie recibe descuento de combo.
   * Si hay 1 kit completo (1xA + 1xB + 1xC) pero el usuario subió A a 3 und., solo 1 und. de A lleva precio combo y 2 und. llevan precio regular.
   */
  getComboBreakdownForItem(item: CartItem): {
    isComboActive: boolean;
    activeSets: number;
    extraRegularUnits: number;
    totalComboItemsCount: number;
    comboUnitPrice: number;
    nonComboUnitPrice: number;
    lineSubtotal: number;
    effectiveAverageUnitPrice: number;
  } {
    const currentItems = this.items();
    const cartSkus = new Set<string>();
    const qtyBySku = new Map<string, number>();
    const qtyByPartId = new Map<number, number>();

    for (const ci of currentItems) {
      if (ci.quantity <= 0) continue;
      const s = (ci.part.sku || '').trim().toUpperCase();
      if (s) {
        cartSkus.add(s);
        qtyBySku.set(s, (qtyBySku.get(s) ?? 0) + ci.quantity);
      }
      qtyByPartId.set(ci.part.id, (qtyByPartId.get(ci.part.id) ?? 0) + ci.quantity);
    }

    const itemSku = (item.part.sku || '').trim().toUpperCase();
    const qty = Math.max(1, item.quantity);
    const nonComboPrice = this.getNonComboUnitPrice(item);

    let bestComboUnitPrice = nonComboPrice;
    let matchedSets = 0;
    let kitItemsCount = 0;

    // 1. Verificar si este ítem es el repuesto principal de un COMBO_SUGERIDO completo
    const promo = this.promotionService.getPromotion(itemSku);
    if (
      promo &&
      promo.active &&
      promo.promoType === 'COMBO_SUGERIDO' &&
      this.promotionService.isComboCompleteInCart(promo, cartSkus)
    ) {
      const sets = this.promotionService.getCompleteComboSetsInCart(promo, qtyBySku);
      if (sets > 0 && promo.promoPrice < bestComboUnitPrice) {
        bestComboUnitPrice = promo.promoPrice;
        matchedSets = Math.min(qty, sets);
        kitItemsCount = this.promotionService.getAllComboSkus(promo).length;
      }
    }

    // 2. Verificar si este ítem es complemento de un COMBO_SUGERIDO completo (todos los artículos presentes)
    const pairedCombo = this.promotionService.findComboWhereComplementIs(itemSku, cartSkus);
    if (pairedCombo) {
      const sets = this.promotionService.getCompleteComboSetsInCart(pairedCombo, qtyBySku);
      const compPrice = this.promotionService.getComplementComboPrice(
        pairedCombo,
        item.part.salePrice,
        itemSku
      );
      if (sets > 0 && compPrice < bestComboUnitPrice) {
        bestComboUnitPrice = compPrice;
        matchedSets = Math.min(qty, sets);
        kitItemsCount = this.promotionService.getAllComboSkus(pairedCombo).length;
      }
    }

    // 3. Verificar Combo Personalizado armado por el cliente (requiere ambos repuestos presentes)
    if (this.isCustomComboActiveOnItem(item)) {
      const customPair = this.customCombos().find(
        (c) =>
          (c.mainPartId === item.part.id || c.complementPartId === item.part.id) &&
          (qtyByPartId.get(c.mainPartId) ?? 0) > 0 &&
          (qtyByPartId.get(c.complementPartId) ?? 0) > 0
      );
      if (customPair) {
        const sets = Math.min(
          qtyByPartId.get(customPair.mainPartId) ?? 0,
          qtyByPartId.get(customPair.complementPartId) ?? 0
        );
        const customComboDiscounted = Number((item.part.salePrice * 0.90).toFixed(2));
        if (sets > 0 && customComboDiscounted < bestComboUnitPrice) {
          bestComboUnitPrice = customComboDiscounted;
          matchedSets = Math.min(qty, sets);
          kitItemsCount = 2;
        }
      }
    }

    if (matchedSets > 0 && bestComboUnitPrice < nonComboPrice) {
      const extraUnits = Math.max(0, qty - matchedSets);
      const lineTotal = Number(
        (matchedSets * bestComboUnitPrice + extraUnits * nonComboPrice).toFixed(2)
      );
      const avgUnit = Number((lineTotal / qty).toFixed(2));
      return {
        isComboActive: true,
        activeSets: matchedSets,
        extraRegularUnits: extraUnits,
        totalComboItemsCount: kitItemsCount,
        comboUnitPrice: bestComboUnitPrice,
        nonComboUnitPrice: nonComboPrice,
        lineSubtotal: lineTotal,
        effectiveAverageUnitPrice: avgUnit,
      };
    }

    const regularLineTotal = Number((nonComboPrice * qty).toFixed(2));
    return {
      isComboActive: false,
      activeSets: 0,
      extraRegularUnits: qty,
      totalComboItemsCount: 0,
      comboUnitPrice: nonComboPrice,
      nonComboUnitPrice: nonComboPrice,
      lineSubtotal: regularLineTotal,
      effectiveAverageUnitPrice: nonComboPrice,
    };
  }

  getLineSubtotal(item: CartItem): number {
    return this.getComboBreakdownForItem(item).lineSubtotal;
  }

  effectiveUnitPrice(item: CartItem): number {
    return this.getComboBreakdownForItem(item).effectiveAverageUnitPrice;
  }

  isComboPriceActiveOnItem(item: CartItem): boolean {
    return this.getComboBreakdownForItem(item).isComboActive;
  }

  /**
   * Solo muestra el aviso de combo incompleto si el cliente PREVIAMENTE eligió ese combo
   * con el botón "Llevar Combo" y luego retiró uno de sus repuestos en el carrito.
   * Si el cliente solo agregó un repuesto individual desde el catálogo, devuelve null.
   */
  getIncompleteComboNoticeForItem(
    item: CartItem
  ): { missingSkus: string[]; missingNames: string[]; totalItems: number } | null {
    if (this.isComboPriceActiveOnItem(item)) return null;
    const selectedMainSkus = this.selectedComboMainSkus();
    if (!selectedMainSkus || selectedMainSkus.length === 0) return null;

    const cartSkus = new Set(
      this.items()
        .filter((i) => i.quantity > 0)
        .map((i) => (i.part.sku || '').trim().toUpperCase())
    );
    const itemSku = (item.part.sku || '').trim().toUpperCase();
    const broken = this.promotionService.findIncompleteComboForCartSku(itemSku, cartSkus);
    if (!broken) return null;

    const brokenMainSku = (broken.promo.sku || '').trim().toUpperCase();
    if (!selectedMainSkus.includes(brokenMainSku)) {
      return null;
    }

    return {
      missingSkus: broken.missingSkus,
      missingNames: broken.missingNames,
      totalItems: broken.totalItems,
    };
  }

  isCustomComboActiveOnItem(item: CartItem): boolean {
    const currentPartIds = new Set(
      this.items()
        .filter((i) => i.quantity > 0)
        .map((i) => i.part.id)
    );
    return this.customCombos().some(
      (c) =>
        (c.mainPartId === item.part.id || c.complementPartId === item.part.id) &&
        currentPartIds.has(c.mainPartId) &&
        currentPartIds.has(c.complementPartId)
    );
  }

  addCustomCombo(mainPart: Part, complementPart: Part, openDrawerAfter = true): void {
    this.refreshPosHoldsAndReconcile(false);
    const remMain = this.getRemainingStockToAdd(mainPart);
    const remComp = this.getRemainingStockToAdd(complementPart);

    if (remMain <= 0 && this.getMyCartQuantity(mainPart.id) === 0) {
      this.toast.warning(
        'Stock insuficiente en el repuesto principal',
        `No hay unidades libres de ${mainPart.name} en este momento.`
      );
      return;
    }
    if (remComp <= 0 && this.getMyCartQuantity(complementPart.id) === 0) {
      this.toast.warning(
        'Stock insuficiente en el complemento',
        `No hay unidades libres de ${complementPart.name} en este momento.`
      );
      return;
    }

    this.items.update((current) => {
      let next = [...current];
      const upsertOne = (target: Part) => {
        const maxAvail = this.getAvailableStockForPart(target);
        if (maxAvail <= 0) return;
        const idx = next.findIndex((i) => i.part.id === target.id);
        if (idx >= 0) {
          next[idx] = {
            part: target,
            quantity: Math.min(next[idx].quantity + 1, maxAvail),
          };
        } else {
          next.push({ part: target, quantity: 1 });
        }
      };
      upsertOne(mainPart);
      upsertOne(complementPart);
      return next;
    });

    this.customCombos.update((list) => {
      const exists = list.some(
        (c) =>
          (c.mainPartId === mainPart.id && c.complementPartId === complementPart.id) ||
          (c.mainPartId === complementPart.id && c.complementPartId === mainPart.id)
      );
      if (!exists) {
        return [...list, { mainPartId: mainPart.id, complementPartId: complementPart.id, discountPercent: 10 }];
      }
      return list;
    });

    this.persist();
    this.persistCustomCombos();
    this.toast.success(
      '¡Combo Personalizado activado en tu carrito!',
      `Se combinaron ${mainPart.name} + ${complementPart.name} con 10% de ahorro conjunto.`
    );
    this.syncReservationWithServer(true);
    if (openDrawerAfter) {
      this.isDrawerOpen.set(true);
    }
  }

  getMyCartQuantity(partId: number): number {
    return this.items().find((i) => i.part.id === partId)?.quantity ?? 0;
  }

  getReservedByOthersForPart(part: Part): number {
    const posHold = this.posActiveHolds()[part.id] ?? 0;
    const myQty = this.getMyCartQuantity(part.id);
    if (this.reservedByOthersMap()[part.id] !== undefined) {
      return Math.max(posHold, this.reservedByOthersMap()[part.id]);
    }
    const serverOthers = Math.max(0, (part.reservedQuantity ?? 0) - myQty);
    return Math.max(posHold, serverOthers);
  }

  getAvailableStockForPart(part: Part): number {
    const reservedByOthers = this.getReservedByOthersForPart(part);
    return Math.max(0, part.stockQuantity - reservedByOthers);
  }

  getRemainingStockToAdd(part: Part): number {
    const availForCart = this.getAvailableStockForPart(part);
    const myQty = this.getMyCartQuantity(part.id);
    return Math.max(0, availForCart - myQty);
  }

  getTotalReservedDisplay(part: Part): number {
    const others = this.getReservedByOthersForPart(part);
    const myQty = this.getMyCartQuantity(part.id);
    return others + myQty;
  }

  openDrawer(): void {
    this.isDrawerOpen.set(true);
    this.refreshPosHoldsAndReconcile(false);
    if (this.items().length > 0) {
      this.syncReservationWithServer(false);
    }
  }

  closeDrawer(): void {
    this.isDrawerOpen.set(false);
  }

  toggleDrawer(): void {
    this.isDrawerOpen.update((v) => !v);
  }

  addPart(part: Part, quantity = 1, openDrawerAfter = false): void {
    this.refreshPosHoldsAndReconcile(false);
    const maxAvail = this.getAvailableStockForPart(part);
    const remainingToAdd = this.getRemainingStockToAdd(part);

    if (part.stockQuantity <= 0 || maxAvail <= 0 || remainingToAdd <= 0) {
      if (part.stockQuantity > 0 && maxAvail <= 0) {
        const posHold = this.posActiveHolds()[part.id] ?? 0;
        this.toast.warning(
          'Stock en estado RESERVADO',
          posHold > 0
            ? `Las unidades de ${part.name} están siendo atendidas en Caja / Punto de Venta en este momento.`
            : `Las ${part.stockQuantity} und. de ${part.name} están reservadas temporalmente por otro cliente en proceso de compra.`
        );
      } else if (remainingToAdd <= 0 && maxAvail > 0) {
        this.toast.warning(
          'Máximo stock disponible en tu carrito',
          `Ya tienes las ${maxAvail} und. disponibles de ${part.name} en tu carrito.`
        );
      } else {
        this.toast.warning('Sin stock disponible', `El repuesto ${part.sku} se encuentra agotado.`);
      }
      return;
    }

    let cappedByReservation = false;
    this.items.update((current) => {
      const idx = current.findIndex((i) => i.part.id === part.id);
      if (idx >= 0) {
        const desired = current[idx].quantity + quantity;
        if (desired > maxAvail) {
          cappedByReservation = true;
        }
        const nextQty = Math.min(desired, maxAvail);
        const clone = [...current];
        clone[idx] = { part, quantity: nextQty };
        return clone;
      }
      if (quantity > maxAvail) {
        cappedByReservation = true;
      }
      return [...current, { part, quantity: Math.min(quantity, maxAvail) }];
    });

    this.persist();
    if (cappedByReservation) {
      this.toast.warning(
        'Cantidad ajustada por reserva activa',
        `Solo hay ${maxAvail} und. disponibles de ${part.name} (el resto está en estado RESERVADO).`
      );
    } else {
      this.toast.success(
        'Agregado y reservado en tu carrito',
        `${part.name} (${part.oemCode || part.sku}) — Stock en estado RESERVADO temporalmente.`
      );
    }

    this.syncReservationWithServer(true);
    if (openDrawerAfter) {
      this.isDrawerOpen.set(true);
    }
  }

  addCombo(mainPart: Part, complementPart: Part | Part[], openDrawerAfter = true): void {
    this.refreshPosHoldsAndReconcile(false);
    const complements = Array.isArray(complementPart) ? complementPart : [complementPart];

    const remMain = this.getRemainingStockToAdd(mainPart);
    if (remMain <= 0 && this.getMyCartQuantity(mainPart.id) === 0) {
      this.toast.warning(
        'Stock insuficiente en el repuesto principal',
        `No hay unidades libres de ${mainPart.name} en este momento.`
      );
      return;
    }

    for (const comp of complements) {
      const remComp = this.getRemainingStockToAdd(comp);
      if (remComp <= 0 && this.getMyCartQuantity(comp.id) === 0) {
        this.toast.warning(
          'Stock insuficiente en complemento del combo',
          `No hay unidades libres de ${comp.name} en este momento.`
        );
        return;
      }
    }

    this.items.update((current) => {
      let next = [...current];
      const upsertOne = (target: Part) => {
        const maxAvail = this.getAvailableStockForPart(target);
        if (maxAvail <= 0) return;
        const idx = next.findIndex((i) => i.part.id === target.id);
        if (idx >= 0) {
          next[idx] = {
            part: target,
            quantity: Math.min(next[idx].quantity + 1, maxAvail),
          };
        } else {
          next.push({ part: target, quantity: 1 });
        }
      };
      upsertOne(mainPart);
      complements.forEach((c) => upsertOne(c));
      return next;
    });

    const mainSkuNorm = (mainPart.sku || '').trim().toUpperCase();
    if (mainSkuNorm) {
      this.selectedComboMainSkus.update((list) =>
        list.includes(mainSkuNorm) ? list : [...list, mainSkuNorm]
      );
      this.persistSelectedCombos();
    }

    this.persist();
    const totalCount = 1 + complements.length;
    this.toast.success(
      `¡Combo de ${totalCount} repuestos agregado al carrito!`,
      `Se incluyeron ${mainPart.name} y sus repuestos complementarios con descuento conjunto aplicado.`
    );
    this.syncReservationWithServer(true);
    if (openDrawerAfter) {
      this.isDrawerOpen.set(true);
    }
  }

  updateQuantity(partId: number, quantity: number): void {
    if (quantity <= 0) {
      this.removePart(partId);
      return;
    }
    this.items.update((current) =>
      current.map((item) => {
        if (item.part.id !== partId) return item;
        const maxAvail = Math.max(1, this.getAvailableStockForPart(item.part));
        return { ...item, quantity: Math.min(quantity, maxAvail) };
      })
    );
    this.persist();
    this.syncReservationWithServer(true);
  }

  removePart(partId: number): void {
    const targetItem = this.items().find((i) => i.part.id === partId);
    const wasInActiveCombo = targetItem ? this.isComboPriceActiveOnItem(targetItem) : false;
    const comboKitSize = targetItem ? this.getComboBreakdownForItem(targetItem).totalComboItemsCount : 0;

    this.items.update((current) => current.filter((i) => i.part.id !== partId));
    this.customCombos.update((list) =>
      list.filter((c) => c.mainPartId !== partId && c.complementPartId !== partId)
    );
    this.persistCustomCombos();
    this.pruneSelectedCombosWithRemainingCart();
    this.reservedByOthersMap.update((map) => {
      const next = { ...map };
      delete next[partId];
      return next;
    });
    this.persist();

    if (wasInActiveCombo && targetItem && this.items().length > 0) {
      this.toast.warning(
        'Promoción de Combo desactivada',
        `Al retirar "${targetItem.part.name}", el combo de ${comboKitSize || 2} artículos quedó incompleto y los repuestos restantes volvieron a su precio regular.`
      );
    }

    if (this.items().length === 0) {
      this.clear();
    } else {
      this.syncReservationWithServer(false);
    }
  }

  clear(): void {
    const currentSessionId = this.reservationSessionId;
    this.items.set([]);
    this.customCombos.set([]);
    this.selectedComboMainSkus.set([]);
    this.persistCustomCombos();
    this.persistSelectedCombos();
    this.setReservationExpiresAt(null);
    this.reservationRemainingSeconds.set(0);
    this.reservedByOthersMap.set({});
    this.persist();
    if (typeof window !== 'undefined') {
      try {
        localStorage.removeItem(ONLINE_ACTIVE_HOLDS_KEY);
        localStorage.removeItem('asuncion_cart_expires_at');
      } catch {
        // ignore
      }
      if (currentSessionId) {
        this.http
          .post(`${this.apiConfig.apiUrl}/catalog/reservations/release`, { sessionId: currentSessionId })
          .pipe(catchError(() => of(null)))
          .subscribe();
      }
      this.syncBus.notifyReservationsUpdated([]);
    }
  }

  syncReservationWithServer(showAdjustToast = true): void {
    this.syncSub?.unsubscribe();
    this.syncSub = this.syncReservationObservable(showAdjustToast).subscribe();
  }

  syncReservationObservable(showAdjustToast = true): Observable<ReservationSyncResponse | null> {
    if (typeof window === 'undefined') return of(null);
    const currentItems = this.items();
    if (currentItems.length === 0) {
      this.clear();
      return of(null);
    }

    // Optimistic local 10-minute timer while server responds
    if (!this.reservationExpiresAt() || this.reservationRemainingSeconds() <= 0) {
      const initExp = Date.now() + 600 * 1000;
      this.setReservationExpiresAt(initExp);
      this.reservationRemainingSeconds.set(600);
    }

    const reqId = ++this.syncRequestId;
    this.isSyncingReservation.set(true);
    const payload = {
      sessionId: this.reservationSessionId,
      items: currentItems.map((i) => ({
        partId: i.part.id,
        quantity: i.quantity,
      })),
    };

    return this.http
      .post<ReservationSyncResponse>(`${this.apiConfig.apiUrl}/catalog/reservations/sync`, payload)
      .pipe(
        tap((res) => {
          if (reqId !== this.syncRequestId) {
            return;
          }
          this.isSyncingReservation.set(false);
          if (!res) return;

          const currentExp = this.reservationExpiresAt();
          let expMs: number;
          if (res.expiresAt) {
            const serverExp = new Date(res.expiresAt).getTime();
            if (currentExp && currentExp > Date.now() && Math.abs(currentExp - serverExp) < 90000) {
              expMs = currentExp;
            } else {
              expMs = serverExp;
            }
          } else {
            expMs = currentExp && currentExp > Date.now() ? currentExp : Date.now() + 600 * 1000;
          }
          this.setReservationExpiresAt(expMs);
          this.reservationRemainingSeconds.set(Math.max(0, Math.floor((expMs - Date.now()) / 1000)));

          const currentPartMap = new Map(this.items().map((i) => [i.part.id, i.part]));
          const othersMap: Record<number, number> = {};
          let anyQuantityReduced = false;
          const adjustments: StockAdjustmentItem[] = [];

          for (const st of res.items || []) {
            othersMap[st.partId] = st.reservedByOthers;
            const partInfo = currentPartMap.get(st.partId);
            const partName = st.name || partInfo?.name || 'Repuesto';
            const partSku = st.sku || partInfo?.sku || '';
            const previouslyGranted = this.lastGrantedQuantities.get(st.partId) ?? 0;

            if (st.reservedQuantity < st.requestedQuantity) {
              anyQuantityReduced = true;
              // Solo mostrar modal de alerta de mostrador si el cliente YA tenía reservadas más unidades
              // y el stock físico bajó o fue tomado en Caja POS mientras compraba.
              const posHold = this.posActiveHolds()[st.partId] ?? 0;
              if (previouslyGranted > st.reservedQuantity && (posHold > 0 || st.physicalStock < previouslyGranted)) {
                const diff = previouslyGranted - st.reservedQuantity;
                adjustments.push({
                  partId: st.partId,
                  partName,
                  partSku,
                  previousQuantity: previouslyGranted,
                  newQuantity: st.reservedQuantity,
                  isFullyDepleted: st.reservedQuantity === 0,
                  reason: st.reservedQuantity === 0
                    ? 'Se agotaron las unidades disponibles por una compra en mostrador de tienda física / ajuste de almacén.'
                    : `Se redujo en ${diff} und. debido a una venta presencial prioritaria en mostrador de tienda física. Las ${st.reservedQuantity} und. restantes quedan aseguradas para ti.`,
                });
              } else if (showAdjustToast) {
                this.toast.warning(
                  'Máximo stock disponible',
                  st.reservedQuantity > 0
                    ? `Solo contamos con ${st.reservedQuantity} und. disponibles de ${partName} en almacén.`
                    : `No quedan unidades disponibles de ${partName}.`
                );
              }
            }

            this.lastGrantedQuantities.set(st.partId, st.reservedQuantity);
          }

          this.reservedByOthersMap.set(othersMap);
          this.syncBus.notifyReservationsUpdated(res.items ? res.items.map((it) => it.partId) : []);
          this.syncBus.notifyCatalogRefresh();

          if (adjustments.length > 0) {
            this.activeStockAlert.set({
              title: 'Actualización de Inventario en tu Carrito',
              subtitle: 'Detectamos un cambio en el stock físico de almacén mientras preparabas tu pedido.',
              items: adjustments,
              timestamp: Date.now(),
            });
          }

          const statusByPart = new Map((res.items || []).map((it) => [it.partId, it]));
          this.items.update((list) =>
            list
              .map((cartItem) => {
                const st = statusByPart.get(cartItem.part.id);
                if (!st) return cartItem;
                return {
                  ...cartItem,
                  part: {
                    ...cartItem.part,
                    stockQuantity: st.physicalStock,
                    reservedQuantity: st.reservedByOthers + st.reservedQuantity,
                    availableStock: st.availableForYou,
                  },
                  quantity: anyQuantityReduced ? st.reservedQuantity : cartItem.quantity,
                };
              })
              .filter((cartItem) => cartItem.quantity > 0)
          );
          this.persist();
        }),
        catchError(() => {
          this.isSyncingReservation.set(false);
          return of(null);
        })
      );
  }

  private getStorageKey(): string {
    const user = this.authService.currentUser();
    if (user && user.id) {
      return `asuncion_cart_user_${user.id}_v2`;
    }
    return GUEST_CART_KEY;
  }

  private persist(): void {
    if (typeof window !== 'undefined') {
      const key = this.getStorageKey();
      const serialized = JSON.stringify(this.items());
      localStorage.setItem(key, serialized);
      this.publishOnlineHolds(this.items());
    }
  }

  private loadCustomCombos(): CustomComboPair[] {
    if (typeof window === 'undefined') return [];
    try {
      const raw = localStorage.getItem(CUSTOM_COMBOS_KEY);
      return raw ? JSON.parse(raw) : [];
    } catch {
      return [];
    }
  }

  private persistCustomCombos(): void {
    if (typeof window !== 'undefined') {
      localStorage.setItem(CUSTOM_COMBOS_KEY, JSON.stringify(this.customCombos()));
    }
  }

  private loadSelectedCombos(): string[] {
    if (typeof window === 'undefined') return [];
    try {
      const raw = localStorage.getItem(SELECTED_COMBOS_KEY);
      const parsed = raw ? JSON.parse(raw) : [];
      return Array.isArray(parsed) ? parsed : [];
    } catch {
      return [];
    }
  }

  private persistSelectedCombos(): void {
    if (typeof window !== 'undefined') {
      localStorage.setItem(SELECTED_COMBOS_KEY, JSON.stringify(this.selectedComboMainSkus()));
    }
  }

  private pruneSelectedCombosWithRemainingCart(): void {
    const remainingSkus = new Set(
      this.items()
        .filter((i) => i.quantity > 0)
        .map((i) => (i.part.sku || '').trim().toUpperCase())
    );
    this.selectedComboMainSkus.update((list) =>
      list.filter((mainSku) => {
        const promo = this.promotionService.getPromotion(mainSku);
        if (!promo) return false;
        const allComboSkus = this.promotionService.getAllComboSkus(promo);
        return allComboSkus.some((s) => remainingSkus.has(s));
      })
    );
    this.persistSelectedCombos();
  }

  private loadCartFromKey(key: string): CartItem[] {
    if (typeof window === 'undefined') return [];
    let raw = localStorage.getItem(key);
    if (!raw) {
      const legacy = localStorage.getItem('asuncion_cart_v1');
      if (legacy) {
        localStorage.removeItem('asuncion_cart_v1');
        localStorage.setItem(key, legacy);
        raw = legacy;
      }
    }
    if (!raw) return [];
    try {
      const parsed = JSON.parse(raw) as CartItem[];
      return Array.isArray(parsed) ? parsed : [];
    } catch {
      return [];
    }
  }
}

function mapToNull() {
  return (source: Observable<unknown>): Observable<null> =>
    new Observable((subscriber) => {
      return source.subscribe({
        next: () => subscriber.next(null),
        error: (err) => subscriber.error(err),
        complete: () => subscriber.complete(),
      });
    });
}
