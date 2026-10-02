import urllib.request
import re

url = "https://raw.githubusercontent.com/mrdoob/three.js/master/examples/jsm/math/MarchingCubes.js"
req = urllib.request.Request(url, headers={'User-Agent': 'Mozilla/5.0'})
try:
    with urllib.request.urlopen(req) as response:
        js_code = response.read().decode('utf-8')

    edge_match = re.search(r'const edgeTable = new Int32Array\(\s*\[(.*?)\]\s*\);', js_code, re.DOTALL)
    tri_match = re.search(r'const triTable = new Int32Array\(\s*\[(.*?)\]\s*\);', js_code, re.DOTALL)

    edge_table = edge_match.group(1).replace('\n', ' ').strip()
    tri_table = tri_match.group(1).replace('\n', ' ').strip()

    header = f"""#pragma once
#include <stdint.h>

const int edgeTable[256] = {{
    {edge_table}
}};

const int triTable[256][16] = {{
"""
    
    tri_elements = [x.strip() for x in tri_table.split(',')]
    # tri_table is a flat array of 256 * 16 elements
    for i in range(256):
        row = tri_elements[i*16 : (i+1)*16]
        header += "    { " + ", ".join(row) + " },\n"
    
    header += "};\n"

    with open('android/app/src/main/cpp/MarchingCubesTables.h', 'w') as f:
        f.write(header)
    print("Successfully generated MarchingCubesTables.h")
except Exception as e:
    print("Error:", e)
