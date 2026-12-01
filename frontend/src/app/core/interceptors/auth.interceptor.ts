import { HttpErrorResponse, HttpInterceptorFn } from '@angular/common/http';
import { inject } from '@angular/core';
import { Router } from '@angular/router';
import { catchError, throwError } from 'rxjs';
import { AuthService } from '../services/auth.service';

export const authInterceptor: HttpInterceptorFn = (req, next) => {
  const authService = inject(AuthService);
  const router = inject(Router);
  const token = authService.token();

  // Solo adjuntar JWT a llamadas hacia nuestra propia API (evita CORS preflight en servicios externos como OpenStreetMap Nominatim)
  const isInternalApi =
    req.url.startsWith('/api/') ||
    req.url.includes('asuncion-erp') ||
    req.url.includes('localhost:8080') ||
    req.url.includes('127.0.0.1:8080');

  const authReq =
    token && isInternalApi
      ? req.clone({
          setHeaders: {
            Authorization: `Bearer ${token}`,
          },
        })
      : req;

  return next(authReq).pipe(
    catchError((error: HttpErrorResponse) => {
      if (error.status === 401 && !req.url.includes('/auth/login')) {
        authService.clearInvalidSession();
        const currentUrl = router.url;
        if (
          currentUrl.startsWith('/admin') ||
          currentUrl.startsWith('/warehouse') ||
          currentUrl.startsWith('/delivery') ||
          currentUrl.startsWith('/my-orders')
        ) {
          void router.navigate(['/login'], { queryParams: { returnUrl: currentUrl } });
        }
      }
      return throwError(() => error);
    })
  );
};
