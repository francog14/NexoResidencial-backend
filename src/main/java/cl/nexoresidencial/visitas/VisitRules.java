package cl.nexoresidencial.visitas;

import java.time.*;
import java.util.Locale;

final class VisitRules {
    static final ZoneId ZONE = ZoneId.of("America/Santiago");

    private VisitRules() {}

    static String plate(String raw) {
        if (!raw.matches("[a-zA-Z0-9. -]+")) throw invalidPlate();
        String value = raw.toUpperCase(Locale.ROOT).replaceAll("[. -]", "");
        if (value.length() < 4 || value.length() > 10) throw invalidPlate();
        return value;
    }

    private static IllegalArgumentException invalidPlate() {
        return new IllegalArgumentException("Escribe una patente de 4 a 10 letras o números.");
    }

    /** The active interval excludes its end. Weekday numbers follow ISO (Monday = 1). */
    record Window(LocalDateTime start, LocalDateTime end, String weekdays) {
        Window {
            if (!start.isBefore(end))
                throw new IllegalArgumentException("El término debe ser posterior al inicio.");
            if (ZONE.getRules().getValidOffsets(start).isEmpty() || ZONE.getRules().getValidOffsets(end).isEmpty())
                throw new IllegalArgumentException("Revisa el horario. Una de las horas no existe por el cambio de hora.");
            if (weekdays != null) {
                weekdays = weekdays.replaceAll("[, ]", "");
                if (!weekdays.matches("[1-7]{1,7}") || weekdays.chars().distinct().count() != weekdays.length())
                    throw new IllegalArgumentException("Selecciona los días de la semana, del 1 al 7, sin repetir.");
                if (!start.toLocalTime().isBefore(end.toLocalTime()))
                    throw new IllegalArgumentException("La hora diaria de término debe ser posterior a la de inicio.");
                boolean matches = false;
                for (int i = 0; i < 7 && !start.toLocalDate().plusDays(i).isAfter(end.toLocalDate()); i++) {
                    if (weekdays.contains(String.valueOf(start.plusDays(i).getDayOfWeek().getValue()))) matches = true;
                }
                if (!matches) throw new IllegalArgumentException("Ningún día seleccionado está dentro del rango de fechas.");
            }
        }

        boolean allows(LocalDateTime now) {
            if (now.isBefore(start) || !now.isBefore(end)) return false;
            return weekdays == null || weekdays.contains(String.valueOf(now.getDayOfWeek().getValue()))
                    && !now.toLocalTime().isBefore(start.toLocalTime())
                    && now.toLocalTime().isBefore(end.toLocalTime());
        }
    }
}
