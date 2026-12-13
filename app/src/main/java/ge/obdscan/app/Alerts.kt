package ge.obdscan.app

class Alert(val critical: Boolean, val title: String, val text: String)

/** ცოცხალი მონაცემების მეთვალყურე: ზოგადი ზღვრებით ამოწმებს მაჩვენებლებს. */
object Alerts {
    private fun v(m: Map<String, String>, code: String): Double? =
        m[PIDS.firstOrNull { it.code == code }?.name]?.replace(',', '.')?.toDoubleOrNull()

    fun check(m: Map<String, String>): List<Alert> {
        val out = ArrayList<Alert>()
        val running = (v(m, "0C") ?: 0.0) > 400
        val coolant = v(m, "05")
        val load = v(m, "04")
        val volt = m[VOLT]?.replace(',', '.')?.toDoubleOrNull()
        val lt = v(m, "07")
        val total = lt?.plus(v(m, "06") ?: 0.0)

        if (coolant != null) {
            if (coolant >= 112) out += Alert(true, "ძრავა გადახურებულია (${coolant.toInt()} °C)",
                "უსაფრთხო ადგილას გააჩერე და გამორთე ძრავა. ცხელ ძრავაზე რადიატორის ხუფს ნუ გახსნი.")
            else if (coolant >= 105) out += Alert(false, "ძრავის ტემპერატურა მაღალია (${coolant.toInt()} °C)",
                "შეამცირე დატვირთვა და ადევნე თვალი. შეამოწმე გამაგრილებელი სითხის დონე და ვენტილატორი.")
            if (running && coolant < 50 && load != null && load >= 80) out += Alert(false, "ცივ ძრავაზე მაღალი დატვირთვაა",
                "სანამ ძრავა გათბება, ერიდე მკვეთრ აჩქარებას — ცივი ზეთი ცუდად იცავს ძრავას.")
        }
        if (running && lt != null && total != null) {
            if (lt >= 15 || total >= 25) out += Alert(false, "ნარევი ღარიბია (კორექცია +${total.toInt()}%)",
                "შეამოწმე ჰაერის შეწოვა, MAF სენსორი, საწვავის ფილტრი და ტუმბო.")
            else if (lt <= -15 || total <= -25) out += Alert(false, "ნარევი მდიდარია (კორექცია ${total.toInt()}%)",
                "შეამოწმე ფრქვევანები, ჰაერის ფილტრი და MAF სენსორი.")
        }
        if (volt != null) {
            if (volt > 15.0) out += Alert(false, "ბორტქსელის ძაბვა ზედმეტად მაღალია ($volt V)",
                "შეამოწმე გენერატორის ძაბვის რეგულატორი.")
            else if (running && volt < 13.0) out += Alert(false, "გენერატორი სუსტად ტენის ($volt V)",
                "მომუშავე ძრავაზე ძაბვა ჩვეულებრივ 13.5–14.7 V-ია. შეამოწმე გენერატორი და ღვედი.")
            else if (!running && volt < 11.8) out += Alert(false, "აკუმულატორი დამჯდარია ($volt V)",
                "დატენე ან შეამოწმე აკუმულატორი — შეიძლება მანქანა ვერ დაიქოქოს.")
        }
        v(m, "0F")?.let {
            if (it >= 70) out += Alert(false, "შემავალი ჰაერი ძალიან ცხელია (${it.toInt()} °C)",
                "ძრავა კარგავს სიმძლავრეს. ტურბოიან მანქანაზე შეამოწმე ინტერქულერი.")
        }
        return out.sortedByDescending { it.critical }
    }
}
