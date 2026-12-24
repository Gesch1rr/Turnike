package com.bilet.common.internal;

import com.bilet.common.api.ApiException;
import com.bilet.common.api.CurrentUser;
import com.bilet.common.api.ErrorCode;
import com.bilet.common.api.Role;
import java.util.UUID;
import org.springframework.core.MethodParameter;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;

class CurrentUserArgumentResolver implements HandlerMethodArgumentResolver {

    @Override
    public boolean supportsParameter(MethodParameter parameter) {
        return CurrentUser.class.equals(parameter.getParameterType());
    }

    @Override
    public Object resolveArgument(
            MethodParameter parameter,
            ModelAndViewContainer mavContainer,
            NativeWebRequest webRequest,
            WebDataBinderFactory binderFactory
    ) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication instanceof JwtAuthenticationToken jwtAuth) {
            return fromJwt(jwtAuth.getToken());
        }
        throw new ApiException(ErrorCode.UNAUTHENTICATED);
    }

    private static CurrentUser fromJwt(Jwt jwt) {
        String sub = jwt.getSubject();
        String roleClaim = jwt.getClaimAsString("role");
        if (sub == null || sub.isBlank() || roleClaim == null || roleClaim.isBlank()) {
            throw new ApiException(ErrorCode.UNAUTHENTICATED);
        }
        try {
            UUID userId = UUID.fromString(sub);
            Role role = Role.valueOf(roleClaim);
            return new CurrentUser(userId, role);
        } catch (IllegalArgumentException ex) {
            throw new ApiException(ErrorCode.UNAUTHENTICATED);
        }
    }
}
