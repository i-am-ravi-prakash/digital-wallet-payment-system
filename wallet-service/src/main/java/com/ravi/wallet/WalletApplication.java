package com.ravi.wallet;

import com.nimbusds.jose.*;
import com.nimbusds.jose.crypto.*;
import com.nimbusds.jwt.*;
import jakarta.servlet.http.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.*;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.*;

@io.swagger.v3.oas.annotations.security.SecurityScheme(name="walletToken",
        type=io.swagger.v3.oas.annotations.enums.SecuritySchemeType.HTTP, scheme="bearer", bearerFormat="JWT")
@SpringBootApplication
@EnableScheduling
@RestController
public class WalletApplication implements WebMvcConfigurer {
    public static void main(String[] args) { SpringApplication.run(WalletApplication.class,args); }

    private final JdbcTemplate db;
    private final byte[] secret;
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(11);

    WalletApplication(JdbcTemplate db, @Value("${JWT_SECRET}") String key) {
        this.db=db;
        secret=key.getBytes(StandardCharsets.UTF_8);
        if(secret.length<32) throw new IllegalArgumentException("JWT secret too short");
    }

    record Credentials(@NotNull @Pattern(regexp="[a-z][a-z0-9_]{2,31}") String handle,
                       @NotBlank @Size(min=10,max=72) String password) {}

    @PostMapping("/api/v1/auth/{action:register|login}")
    Map<String,Object> session(@PathVariable String action,@Valid @RequestBody Credentials input) throws Exception {
        if(input.password.getBytes(StandardCharsets.UTF_8).length>72)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Password exceeds 72 bytes");
        UUID id;
        if(action.equals("register")) {
            id=UUID.randomUUID();
            if(db.update("insert into wallets(id,handle,password_hash) values(?,?,?) on conflict do nothing",
                    id,input.handle,encoder.encode(input.password))==0)
                throw new ResponseStatusException(HttpStatus.CONFLICT,"Handle already taken");
        } else {
            var user=db.queryForList("select id,password_hash from wallets where handle=?",input.handle);
            if(user.isEmpty() || !encoder.matches(input.password,(String)user.getFirst().get("password_hash")))
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Invalid credentials");
            id=(UUID)user.getFirst().get("id");
        }
        Instant now=Instant.now();
        var claims=new JWTClaimsSet.Builder().issuer("wallet").subject(id.toString()).issueTime(Date.from(now))
                .expirationTime(Date.from(now.plusSeconds(3600))).build();
        var jwt=new SignedJWT(new JWSHeader(JWSAlgorithm.HS256),claims);
        jwt.sign(new MACSigner(secret));
        String mobile=db.queryForObject("select mobile from wallets where id=?",String.class,id);
        return Map.of("token",jwt.serialize(),"handle",input.handle,"id",id,"mobile",mobile);
    }

    @Override public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new HandlerInterceptor() {
            @Override public boolean preHandle(HttpServletRequest request,HttpServletResponse response,Object handler) {
                response.setHeader("Cache-Control","no-store");
                try {
                    var header=request.getHeader("Authorization");
                    if(header!=null && header.startsWith("Bearer ")) {
                        SignedJWT token=SignedJWT.parse(header.substring(7));
                        if(JWSAlgorithm.HS256.equals(token.getHeader().getAlgorithm()) && token.verify(new MACVerifier(secret))) {
                            var claims=token.getJWTClaimsSet();
                            if("wallet".equals(claims.getIssuer()) && claims.getExpirationTime().after(new Date())) {
                                request.setAttribute("user",UUID.fromString(claims.getSubject()));
                                return true;
                            }
                        }
                    }
                } catch(Exception invalid) { /* Uniform response for malformed or expired tokens. */ }
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Sign in again");
            }
        }).addPathPatterns("/api/v1/**").excludePathPatterns("/api/v1/auth/**");
    }

    @RestControllerAdvice
    static class Errors {
        @ExceptionHandler(ResponseStatusException.class)
        org.springframework.http.ResponseEntity<?> problem(ResponseStatusException error) {
            return org.springframework.http.ResponseEntity.status(error.getStatusCode())
                    .body(Map.of("message",Objects.toString(error.getReason(),"Request rejected")));
        }
    }
}
