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
import org.springframework.transaction.annotation.Transactional;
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

    static final String HANDLE="[a-z][a-z0-9_]{2,31}";
    record Registration(@NotNull @Pattern(regexp=HANDLE) String handle,
                        @NotBlank @Size(max=100) String fullName,
                        @Email @Size(max=255) String email,
                        @NotBlank @Size(min=10,max=72) String password) {}
    record Login(@Pattern(regexp=HANDLE) String handle, @Pattern(regexp=Api.MOBILE) String mobile,
                 @NotBlank @Size(min=10,max=72) String password) {}

    private void checkPassword(String password) {
        if(password.getBytes(StandardCharsets.UTF_8).length>72)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Password exceeds 72 bytes");
    }

    @Transactional(rollbackFor=Exception.class)
    @PostMapping("/api/v1/auth/register")
    public Map<String,Object> register(@Valid @RequestBody Registration input) throws Exception {
        checkPassword(input.password);
        UUID userId=UUID.randomUUID(), walletId=UUID.randomUUID();
        if(db.update("""
                insert into users(user_id,handle,full_name,email,password_hash)
                values(?,?,?,nullif(?,''),?) on conflict(handle) do nothing
                """,userId,input.handle,input.fullName.strip(),input.email,encoder.encode(input.password))==0)
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Handle already taken");
        db.update("insert into wallets(wallet_id,user_id) values(?,?)",walletId,userId);
        db.update("insert into wallet_balance(wallet_id) values(?)",walletId);
        return session(walletId);
    }

    @PostMapping("/api/v1/auth/login")
    Map<String,Object> login(@Valid @RequestBody Login input) throws Exception {
        checkPassword(input.password);
        if((input.handle==null)==(input.mobile==null))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Enter either a handle or a mobile number");
        var rows=db.queryForList("""
                select wallet_id,password_hash from users u join wallets w using(user_id)
                where (handle=? or mobile_number=?) and u.status='ACTIVE' and w.status<>'CLOSED'
                """,input.handle,input.mobile);
        if(rows.isEmpty() || !encoder.matches(input.password,(String)rows.getFirst().get("password_hash")))
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Invalid credentials");
        return session((UUID)rows.getFirst().get("wallet_id"));
    }

    // Keep the original wallet UUID in tokens, API responses and bank operations.
    private Map<String,Object> session(UUID id) throws JOSEException {
        Instant now=Instant.now();
        var claims=new JWTClaimsSet.Builder().issuer("wallet").subject(id.toString()).issueTime(Date.from(now))
                .expirationTime(Date.from(now.plusSeconds(3600))).build();
        var jwt=new SignedJWT(new JWSHeader(JWSAlgorithm.HS256),claims);
        jwt.sign(new MACSigner(secret));
        var profile=db.queryForMap("""
                select wallet_id as id,handle,mobile_number as mobile,full_name as "fullName"
                from wallets join users using(user_id) where wallet_id=?
                """,id);
        profile.put("token",jwt.serialize());
        return profile;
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
                                UUID wallet=UUID.fromString(claims.getSubject());
                                if(Boolean.TRUE.equals(db.queryForObject("""
                                        select exists(select 1 from wallets w join users u using(user_id)
                                          where wallet_id=? and u.status='ACTIVE' and w.status<>'CLOSED')
                                        """,Boolean.class,wallet))) {
                                    request.setAttribute("user",wallet);
                                    return true;
                                }
                            }
                        }
                    }
                } catch(java.text.ParseException | JOSEException | IllegalArgumentException | NullPointerException invalid) { /* Uniform response for malformed or expired tokens. */ }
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
