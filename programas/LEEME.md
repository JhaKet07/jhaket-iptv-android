# Imágenes de los programas destacados

La app JhaKet muestra "Destacados de la TV" cuando no hay partidos. Las imágenes de los
programas salen de esta carpeta (se leen directo desde GitHub, sin usar el servidor).

`programas.json` es una lista. Cada elemento:

    { "buscar": "ahora caigo", "imagen": "ahora-caigo.jpg" }

- `buscar`: una parte del nombre del programa tal como aparece en la guía (sin importar mayúsculas).
- `imagen`: el archivo de esta carpeta (jpg o png, idealmente apaisado, 1280×720).
