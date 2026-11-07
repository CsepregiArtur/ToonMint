package com.toonmint.service;

import com.toonmint.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Generează la pornire imaginile de exemplu care lipsesc.
 *
 * Catalogul de stiluri se poate extinde fără intervenție manuală (vezi
 * {@code backend/scripts/sync-google-styles.py}), iar un stil nou fără fișier
 * {@code <id>.jpg} ar apărea în galerie ca un card gol. Pasul rulează pe un thread
 * separat, ca pornirea aplicației să nu aștepte apelurile AI, și este sărit când
 * providerul este offline ({@code AI_PROVIDER=stub}).
 */
@Component
public class StylePreviewRefresher implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(StylePreviewRefresher.class);

    private final StylePreviewService previews;
    private final AppProperties properties;

    public StylePreviewRefresher(StylePreviewService previews, AppProperties properties) {
        this.previews = previews;
        this.properties = properties;
    }

    /**
     * Pornește generarea în fundal doar dacă există stiluri fără previzualizare.
     */
    @Override
    public void run(ApplicationArguments args) {
        if (!properties.jobs().stylePreviewAuto()) {
            return;
        }
        StylePreviewService.PreviewStatus status = previews.status();
        if (!status.generativeProvider()) {
            log.debug("Skipping automatic style previews: the image provider is offline");
            return;
        }
        if (status.missing().isEmpty()) {
            log.info("Style previews are up to date ({} styles)", status.present().size());
            return;
        }
        log.info("Generating {} missing style previews in the background: {}",
                status.missing().size(), status.missing());
        Thread worker = new Thread(this::generateMissing, "style-preview-refresh");
        worker.setDaemon(true);
        worker.start();
    }

    /**
     * Generează doar previzualizările lipsă; o eroare nu poate opri aplicația.
     */
    private void generateMissing() {
        try {
            StylePreviewService.GenerationResult result = previews.generate(List.of(), true, 0);
            result.failures().forEach(failure ->
                    log.warn("Style preview for {} could not be generated: {}",
                            failure.styleId(), failure.reason()));
            log.info("Automatic style previews finished: {} generated, {} failed, hero updated={}",
                    result.generated().size(), result.failures().size(), result.heroUpdated());
        } catch (RuntimeException ex) {
            log.warn("Automatic style preview generation stopped: {}", ex.getMessage());
        }
    }
}
