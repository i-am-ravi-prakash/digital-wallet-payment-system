package com.ravi.wallet;

import com.ravi.telemetry.*;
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

import org.springframework.web.bind.annotation.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.*;

@io.swagger.v3.oas.annotations.security.SecurityScheme(name="walletToken",
        type=io.swagger.v3.oas.annotations.enums.SecuritySchemeType.HTTP, scheme="bearer", bearerFormat="JWT")
@org.springframework.context.annotation.Import(PublicHealth.class)
@SpringBootApplication
@EnableScheduling
@RestController
public class WalletApplication implements WebMvcConfigurer {
    @org.springframework.context.annotation.Bean
    RequestContext requestContext(io.micrometer.core.instrument.MeterRegistry meters) { return new RequestContext(meters); }

    public static void main(String[] args) { SpringApplication.run(WalletApplication.class,args); }

    private final JdbcTemplate db;
    private final byte[] secret;
    private final Pins pins;

    WalletApplication(JdbcTemplate db,Pins pins, @Value("${JWT_SECRET}") String key) {
        this.db=db;
        this.pins=pins;
        secret=key.getBytes(StandardCharsets.UTF_8);
        if(secret.length<32) throw new IllegalArgumentException("JWT secret too short");
    }

    record Registration(@NotBlank @Size(max=100) String fullName,
                        @Email @Size(max=255) String email,
                        String mpin,String transactionPin) {
        public String toString() { return "[redacted]"; }
    }
    record Login(@NotNull @Pattern(regexp=Api.MOBILE) String mobile,String mpin) {
        public String toString() { return "[redacted]"; }
    }

    @Transactional(rollbackFor=Exception.class)
    @PostMapping("/api/v1/auth/register")
    public Map<String,Object> register(@Valid @RequestBody Registration input) throws Exception {
        UUID userId=UUID.randomUUID(), walletId=UUID.randomUUID();
        int inserted=0;
        for(int attempt=0;attempt<3 && inserted==0;attempt++) {
            String internal="w_"+UUID.randomUUID().toString().replace("-","").substring(0,30);
            inserted=db.update("""
                    insert into users(user_id,handle,full_name,email)
                    values(?,?,?,nullif(?,'')) on conflict(handle) do nothing
                    """,userId,internal,input.fullName.strip(),input.email);
        }
        if(inserted==0) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Please retry registration");
        db.update("insert into wallets(wallet_id,user_id) values(?,?)",walletId,userId);
        db.update("insert into wallet_balance(wallet_id) values(?)",walletId);
        pins.enroll(walletId,input.mpin,input.transactionPin);
        return session(walletId,1);
    }

    @PostMapping("/api/v1/auth/login")
    Map<String,Object> login(@Valid @RequestBody Login input) throws Exception {
        pins.throttle("login:"+input.mobile,30);
        var rows=db.queryForList("""
                select wallet_id from users u join wallets w using(user_id)
                where mobile_number=? and u.status='ACTIVE' and w.status<>'CLOSED'
                """,input.mobile);
        if(rows.isEmpty()) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Invalid credentials");
        UUID id=(UUID)rows.getFirst().get("wallet_id");
        long version=pins.verify(id,PinCodec.Type.MPIN,input.mpin,null,null);
        return session(id,version);
    }

    @PostMapping("/api/v1/pins/change")
    Object change(@RequestAttribute UUID user,@RequestAttribute long version,@RequestBody Pins.Change input) {
        if(input.newPin()==null) throw Pins.bad("Enter a new PIN.");
        pins.throttle("change:"+user,15);
        pins.verify(user,input.type(),input.currentPin(),input.newPin(),version);
        return Map.of("changed",true);
    }

    private Map<String,Object> session(UUID id,long version) throws JOSEException {
        Instant now=Instant.now();
        var claims=new JWTClaimsSet.Builder().issuer("wallet").claim("version",version).subject(id.toString()).issueTime(Date.from(now))
                .expirationTime(Date.from(now.plusSeconds(3600))).build();
        var jwt=new SignedJWT(new JWSHeader(JWSAlgorithm.HS256),claims);
        jwt.sign(new MACSigner(secret));
        var profile=db.queryForMap("""
                select wallet_id as id,mobile_number as mobile,full_name as "fullName"
                from wallets join users using(user_id) where wallet_id=?
                """,id);
        profile.put("token",jwt.serialize());
        return profile;
    }

    @Override public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new HandlerInterceptor() {
            @Override public boolean preHandle(HttpServletRequest request,HttpServletResponse response,Object handler) {
                response.setHeader("Cache-Control","no-store");
                if("POST".equals(request.getMethod())) pins.throttle("ip:"+request.getRemoteAddr(),180);
                if(Set.of("/api/v1/auth/login","/api/v1/auth/register").contains(request.getRequestURI())) return true;
                try {
                    var header=request.getHeader("Authorization");
                    if(header!=null && header.startsWith("Bearer ")) {
                        SignedJWT token=SignedJWT.parse(header.substring(7));
                        if(JWSAlgorithm.HS256.equals(token.getHeader().getAlgorithm()) && token.verify(new MACVerifier(secret))) {
                            var claims=token.getJWTClaimsSet();
                            if("wallet".equals(claims.getIssuer()) && claims.getExpirationTime().after(new Date())) {
                                UUID wallet=UUID.fromString(claims.getSubject());
                                Long version=claims.getLongClaim("version");
                                if(version!=null && Boolean.TRUE.equals(db.queryForObject("""
                                        select exists(select 1 from wallets w join users u using(user_id)
                                          join wallet_credentials using(wallet_id) where wallet_id=? and version=? and u.status='ACTIVE' and w.status<>'CLOSED')
                                        """,Boolean.class,wallet,version))) {
                                    request.setAttribute("user",wallet);
                                    request.setAttribute("version",version);
                                    return true;
                                }
                            }
                        }
                    }
                } catch(java.text.ParseException | JOSEException | IllegalArgumentException | NullPointerException invalid) { /* Uniform response for malformed or expired tokens. */ }
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Sign in again");
            }
        }).addPathPatterns("/api/v1/**");
    }

    @RestControllerAdvice
    static class Errors {
        @ExceptionHandler({org.springframework.web.bind.MethodArgumentNotValidException.class,
                org.springframework.http.converter.HttpMessageNotReadableException.class})
        @ResponseStatus(HttpStatus.BAD_REQUEST)
        Object malformed() { return Map.of("message","Check the fields and try again."); }

        @ExceptionHandler(ResponseStatusException.class)
        org.springframework.http.ResponseEntity<?> problem(ResponseStatusException error) {
            return org.springframework.http.ResponseEntity.status(error.getStatusCode())
                    .body(Map.of("message",Objects.toString(error.getReason(),"Request rejected")));
        }
    }
}
