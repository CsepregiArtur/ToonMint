package com.toonmint.config;

import com.toonmint.domain.SubscriptionType;
import com.toonmint.domain.User;
import com.toonmint.domain.UserRole;
import com.toonmint.repository.UserRepository;
import com.toonmint.service.AccountService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Ține conturile demo în starea cerută de configurație.
 *
 * <ul>
 *   <li>cu {@code app.demo.enabled=true} le creează dacă lipsesc;</li>
 *   <li>cu flagul oprit (sau pe profilul {@code prod}) le <strong>șterge</strong>
 *       dacă au rămas în baza de date.</li>
 * </ul>
 *
 * <p>Al doilea pas există pentru că un cont creat cândva cu demo pornit rămâne
 * altfel veșnic în baza de date: oprirea flagului doar nu mai creează altele noi.
 * Ștergerea folosește anonimizarea GDPR deja existentă (rândul rămâne pentru
 * tranzacțiile fiscale, dar emailul, parola și creditele dispar), deci nu rupe
 * cheile străine din `jobs` sau `credit_transactions`.
 *
 * <p>Verificarea se face la runtime, nu prin {@code @ConditionalOnProperty}: Spring
 * AOT evaluează condițiile la build, deci un seeder coapte în imaginea nativă ar
 * rula și în producție, oricât de „oprit” ar fi flagul la pornire.
 */
@Component
public class DemoDataSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DemoDataSeeder.class);

    // Adresele livrate ca implicit. Sunt șterse și dacă mediul le-a schimbat între
    // timp, altfel un cont creat pe configurația veche ar rămâne în urmă.
    private static final String DEFAULT_DEMO_USER_EMAIL = "demo@toonmint.local";
    private static final String DEFAULT_DEMO_ADMIN_EMAIL = "operator@toonmint.local";

    private final AppProperties properties;
    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final AccountService accountService;
    private final Environment environment;

    public DemoDataSeeder(AppProperties properties, UserRepository userRepository, PasswordEncoder passwordEncoder,
                          AccountService accountService, Environment environment) {
        this.properties = properties;
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.accountService = accountService;
        this.environment = environment;
    }

    /**
     * Creează conturile demo sau, dacă demo-ul e oprit, le șterge pe cele rămase.
     */
    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        AppProperties.Demo demo = properties.demo();
        if (!demo.enabled() || environment.acceptsProfiles(Profiles.of("prod"))) {
            removeLeftoverDemoAccounts(demo);
            return;
        }
        seed(demo.userEmail(), demo.userPassword(), demo.userCredits(), UserRole.USER, "Demo user");
        seed(demo.adminEmail(), demo.adminPassword(), demo.adminCredits(), UserRole.ADMIN, "Demo operator");
        log.warn("Demo accounts are enabled (app.demo.enabled=true). "
                + "Sign in with {} / {} or {} / {}",
                demo.userEmail(), demo.userPassword(), demo.adminEmail(), demo.adminPassword());
    }

    /**
     * Anonimizează conturile demo rămase în baza de date după ce demo-ul a fost oprit.
     *
     * <p>Contul de operator configurat prin `app.admin.email` este păstrat: dacă
     * cineva a folosit aceeași adresă pentru administrare, ștergerea ar bloca
     * consola de operator.
     */
    private void removeLeftoverDemoAccounts(AppProperties.Demo demo) {
        Set<String> candidates = new LinkedHashSet<>();
        addCandidate(candidates, demo.userEmail());
        addCandidate(candidates, demo.adminEmail());
        addCandidate(candidates, DEFAULT_DEMO_USER_EMAIL);
        addCandidate(candidates, DEFAULT_DEMO_ADMIN_EMAIL);

        String operator = properties.admin() == null ? null : properties.admin().email();
        for (String email : candidates) {
            if (operator != null && !operator.isBlank() && operator.trim().equalsIgnoreCase(email)) {
                log.warn("Not removing the demo-looking account {}: it is the configured operator", email);
                continue;
            }
            userRepository.findByEmailIgnoreCase(email).ifPresent(user -> {
                if (user.isDeleted()) {
                    return;
                }
                // Aceeași ștergere ca la cererea utilizatorului: sesiunile, codurile de
                // verificare și joburile dispar, iar rândul rămâne anonimizat pentru
                // tranzacțiile fiscale.
                accountService.deleteAccount(user.getId());
                log.warn("Removed the leftover demo account {} (app.demo.enabled=false)", email);
            });
        }
    }

    /**
     * Adaugă o adresă în lista de candidați, normalizată, ignorând valorile goale.
     */
    private void addCandidate(Set<String> candidates, String email) {
        if (email != null && !email.isBlank()) {
            candidates.add(email.trim().toLowerCase(Locale.ROOT));
        }
    }

    /**
     * Inserează un cont demo și îi acordă creditele inițiale, dacă emailul e liber.
     * Conturile demo sunt considerate de încredere, deci marcate ca verificate.
     */
    private void seed(String email, String password, int credits, UserRole role, String displayName) {
        if (email == null || email.isBlank()) {
            return;
        }
        String normalized = email.trim().toLowerCase(Locale.ROOT);
        User existing = userRepository.findByEmailIgnoreCase(normalized).orElse(null);
        if (existing != null) {
            if (!existing.isEmailVerified()) {
                existing.markEmailVerified();
                userRepository.save(existing);
                log.info("Marked demo {} account {} as verified", role, normalized);
            }
            return;
        }
        User user = new User(normalized, passwordEncoder.encode(password), displayName);
        user.setRole(role);
        user.setCreditBalance(Math.max(0, credits));
        user.setSubscriptionType(role == UserRole.ADMIN ? SubscriptionType.YEARLY : SubscriptionType.WEEKLY);
        user.markEmailVerified();
        userRepository.save(user);
        log.info("Seeded demo {} account {} with {} credits", role, normalized, credits);
    }
}
