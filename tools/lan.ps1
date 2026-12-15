function Assert-LanAddress([string]$Address){
    $ip=$null
    if(![ipaddress]::TryParse($Address,[ref]$ip) -or $ip.ToString() -cne $Address -or
       $Address -notmatch '^(10\.|172\.(1[6-9]|2[0-9]|3[01])\.|192\.168\.)'){
        throw 'Expected a private IPv4 address'
    }
}
